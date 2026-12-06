// A7: synchronizacja na udawanym serwerze w pamięci (zachowanie jak server/app.py na main: zapis po id
// bez dubli, server_seq, PEŁNA historia innych punktów niezależnie od kursora, last_sync). Bez sieci.
package eu.europa.ec.euidi.verifier.aid

import kotlinx.coroutines.test.runTest
import okio.FileSystem
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Minimalna kopia logiki serwera B do testów. */
private class FakeServer : SyncTransport {
    val rows = mutableListOf<Pair<Long, AidRecord>>() // server_seq → rekord
    val lastSync = mutableMapOf<String, String>()
    val requests = mutableListOf<SyncRequest>()
    var clock = 0
    var fail: SyncException? = null

    override suspend fun send(serverUrl: String, token: String, request: SyncRequest): SyncResponse {
        fail?.let { throw it }
        assertEquals("demo-token", token)
        requests += request
        for (r in request.records) {
            if (rows.none { it.second.id == r.id }) rows += (rows.size + 1L) to r
        }
        lastSync[request.pointId] = "2026-12-06T11:${(clock++).toString().padStart(2, '0')}:00Z"
        return SyncResponse(
            accepted = request.records.map { it.id },
            records = rows.filter { (_, r) -> r.pointId != request.pointId }.map { it.second },
            cursor = rows.size.toLong(),
            lastSync = lastSync.toMap(),
        )
    }
}

@OptIn(ExperimentalTime::class)
class AidSyncTest {

    private val fs = FileSystem.SYSTEM
    private val dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "aid-sync-test-${newUuid()}"
    private val action = AidConfig.parse(File("src/commonMain/composeResources/files/aid/action.json").readText())
    private val server = FakeServer()

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir)

    private fun store() = AidStore(fs, dir)
    private fun engine(s: AidStore) =
        AidEngine(s, action = { action }, now = { Instant.parse("2026-12-06T12:00:00Z") })
    private fun sync(s: AidStore) = AidSync(s, server, action = { action })

    private val wallet = Person("Żółć-Ślązak", "Łukasz", "1985-12-31", IdSource.EUDI)
    private val manual = Person("zolc slazak", "lukasz", "1985-12-31", IdSource.MANUAL)

    @Test
    fun fullDemoPathBTurnsRedAfterSync() = runTest {
        val s = store()
        s.setServerUrl("192.168.43.10:8000")
        val e = engine(s)

        // 1. Punkt A: portfel → Wydaj.
        e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI)
        // 2. Punkt B: wpis ręczny tej samej osoby → ZIELONY (B nic nie wie).
        val fpB = e.fingerprint(manual)
        assertEquals(Decision.Green, e.evaluate("P-B", fpB).first().decision)

        // 3. Synchronizacja obu profili.
        assertEquals(SyncResult.Ok(sent = 1, received = 0), sync(s).sync("P-A"))
        assertEquals(SyncResult.Ok(sent = 0, received = 1), sync(s).sync("P-B"))

        // 4. Punkt B: CZERWONY „wydano w OPS”.
        val d = engine(store()).evaluate("P-B", fpB).first().decision
        assertIs<Decision.Red>(d)
        assertEquals("OPS", d.org)
    }

    @Test
    fun repeatedSyncDoesNotDuplicate() = runTest {
        val s = store()
        s.setServerUrl("http://x:8000")
        val e = engine(s)
        e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI)
        assertEquals(SyncResult.Ok(sent = 1, received = 0), sync(s).sync("P-A"))
        // Druga synchronizacja wysyła wpis ponownie (bezpieczna powtórka), ale nic nowego.
        assertEquals(SyncResult.Ok(sent = 0, received = 0), sync(s).sync("P-A"))
        assertEquals(1, server.rows.size)
        assertTrue(store().pending("P-A").isEmpty())
    }

    @Test
    fun serverLostDataGetsOwnRecordsBack() = runTest {
        val s = store()
        s.setServerUrl("http://x:8000")
        val e = engine(s)
        e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI)
        sync(s).sync("P-A")
        server.rows.clear() // reset bazy serwera
        sync(s).sync("P-A")
        assertEquals(1, server.rows.size)
        // Punkt B znowu widzi wydanie z A → CZERWONY.
        sync(s).sync("P-B")
        assertIs<Decision.Red>(engine(store()).evaluate("P-B", e.fingerprint(manual)).first().decision)
    }

    @Test
    fun newServerGetsAllOwnRecords() = runTest {
        val s = store()
        s.setServerUrl("http://laptop-b:8000")
        val e = engine(s)
        e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI)
        sync(s).sync("P-A")
        // Zmiana serwera: inna maszyna, pusta baza.
        val other = FakeServer()
        s.setServerUrl("http://57.131.159.119:8000")
        AidSync(s, other, action = { action }).sync("P-A")
        assertEquals(1, other.rows.size)
    }

    @Test
    fun idEncStoredAtIssueIsSentAndVoidHasNone() = runTest {
        val s = store()
        s.setServerUrl("http://x:8000")
        val e = engine(s)
        val enc = "A".repeat(342)
        val issued = e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI, idEnc = enc)
        e.void("P-A", issued)
        sync(store()).sync("P-A") // po „restarcie”: szyfrogram z pliku, nie liczony od nowa
        val sent = server.requests.last().records
        assertEquals(enc, sent.first { it.kind == RecordKind.ISSUE }.idEnc)
        assertEquals(null, sent.first { it.kind == RecordKind.VOID }.idEnc)
    }

    @Test
    fun receivedCountsOnlyNewRecords() = runTest {
        val s = store()
        s.setServerUrl("http://x:8000")
        val e = engine(s)
        e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI)
        sync(s).sync("P-A")
        assertEquals(SyncResult.Ok(0, 1), sync(s).sync("P-B"))
        // Serwer oddaje pełną historię, ale to nic nowego.
        assertEquals(SyncResult.Ok(0, 0), sync(s).sync("P-B"))
    }

    @Test
    fun cursorSentAndReceivedOnlyOnce() = runTest {
        val s = store()
        s.setServerUrl("http://x:8000")
        val e = engine(s)
        e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI)
        sync(s).sync("P-A")
        assertEquals(SyncResult.Ok(0, 1), sync(s).sync("P-B"))
        assertEquals(SyncResult.Ok(0, 0), sync(s).sync("P-B"))
        assertEquals(listOf(0L, 0L, 1L), server.requests.map { it.cursor })
        assertEquals(1, store().records("P-B").size)
    }

    @Test
    fun lastSyncMakesExpensiveGreen() = runTest {
        val s = store()
        s.setServerUrl("http://x:8000")
        val e = engine(s)
        val fp = e.fingerprint(wallet)
        assertIs<Decision.Yellow>(e.evaluate("P-B", fp).first { it.resource.code == "AGREGAT" }.decision)
        sync(s).sync("P-A") // serwer zna P-A od 11:00
        sync(s).sync("P-B")
        assertEquals(Decision.Green, e.evaluate("P-B", fp).first { it.resource.code == "AGREGAT" }.decision)
    }

    @Test
    fun orderVoidThenExpensiveThenRest() {
        fun r(id: String, kind: RecordKind, res: String) =
            AidRecord(id, "P-A", kind, if (kind == RecordKind.VOID) "x" else null, "fp", res, IdSource.EUDI, "t")
        val ordered = AidSync.order(
            listOf(
                r("1", RecordKind.ISSUE, "OSUSZACZ"),
                r("2", RecordKind.RESERVE, "AGREGAT"),
                r("3", RecordKind.VOID, "OSUSZACZ"),
                r("4", RecordKind.ISSUE, "OSUSZACZ"),
            ),
            action,
        )
        assertEquals(listOf("3", "2", "1", "4"), ordered.map { it.id })
    }

    @Test
    fun errorsAreReportedAndNothingIsLost() = runTest {
        val s = store()
        val e = engine(s)
        e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI)
        assertEquals(SyncResult.Failed("Wpisz adres serwera"), sync(s).sync("P-A"))

        s.setServerUrl("http://x:8000")
        server.fail = SyncException("Brak połączenia z serwerem. Sprawdź sieć i adres.")
        assertIs<SyncResult.Failed>(sync(s).sync("P-A"))
        assertEquals(1, store().pending("P-A").size) // nadal czeka na wysłanie
    }

    @Test
    fun urlNormalization() {
        assertEquals("http://192.168.43.10:8000", AidSync.normalizeUrl(" 192.168.43.10:8000/ "))
        assertEquals("https://raz.example", AidSync.normalizeUrl("https://raz.example/"))
    }

    @Test
    fun requestJsonMatchesContract() {
        val req = SyncRequest(
            "P-B", 12,
            listOf(AidRecord("u1", "P-B", RecordKind.ISSUE, null, "fp", "OSUSZACZ", IdSource.MANUAL, "2026-12-06T09:14:03Z")),
        )
        val expected = """{"point_id":"P-B","cursor":12,"records":[{"id":"u1","point_id":"P-B","kind":"ISSUE",""" +
            """"ref":null,"fp":"fp","resource":"OSUSZACZ","source":"MANUAL","device_ts":"2026-12-06T09:14:03Z"}]}"""
        assertEquals(expected, AidJson.encodeToString(req))
        val resp = AidJson.decodeFromString<SyncResponse>(
            """{"accepted":["u1"],"records":[],"cursor":19,"last_sync":{"P-A":"2026-12-06T09:20:11Z"}}"""
        )
        assertEquals(19, resp.cursor)
    }
}
