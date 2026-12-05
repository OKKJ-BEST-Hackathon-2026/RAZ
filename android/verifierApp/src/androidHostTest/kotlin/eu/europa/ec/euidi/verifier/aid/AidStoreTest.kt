// A3: zapis lokalny na prawdziwym katalogu tymczasowym („restart” = nowa instancja na tym samym katalogu).
package eu.europa.ec.euidi.verifier.aid

import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AidStoreTest {

    private val fs = FileSystem.SYSTEM
    private val dir: Path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "aid-store-test-${newUuid()}"

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir)

    private fun store() = AidStore(fs, dir)

    private fun rec(id: String, point: String, fp: String = "fpA", kind: RecordKind = RecordKind.ISSUE) =
        AidRecord(
            id = id, pointId = point, kind = kind, fp = fp, resource = "OSUSZACZ",
            source = IdSource.EUDI, deviceTs = "2026-12-06T09:14:03Z",
        )

    @Test
    fun recordSurvivesRestart() = runTest {
        store().append("P-A", rec("r1", "P-A"))
        val after = store().records("P-A")
        assertEquals(listOf(rec("r1", "P-A")), after)
    }

    @Test
    fun profilesAreSeparate() = runTest {
        val s = store()
        s.append("P-A", rec("r1", "P-A"))
        assertTrue(s.records("P-B").isEmpty())
        assertTrue(fs.exists(dir / "records-P-A.jsonl"))
        assertTrue(!fs.exists(dir / "records-P-B.jsonl"))
    }

    @Test
    fun appendIsIdempotentAndChecksPoint() = runTest {
        val s = store()
        s.append("P-A", rec("r1", "P-A"))
        s.append("P-A", rec("r1", "P-A"))
        assertEquals(1, store().records("P-A").size)
        assertFailsWith<IllegalArgumentException> { s.append("P-A", rec("r2", "P-B")) }
    }

    @Test
    fun pendingUntilAccepted() = runTest {
        val s = store()
        s.append("P-A", rec("r1", "P-A"))
        s.append("P-A", rec("r2", "P-A"))
        assertEquals(listOf("r1", "r2"), s.pending("P-A").map { it.id })

        s.applySync("P-A", accepted = listOf("r1"), received = emptyList(), cursor = 3, lastSync = emptyMap())
        assertEquals(listOf("r2"), s.pending("P-A").map { it.id })
        // Po restarcie też.
        assertEquals(listOf("r2"), store().pending("P-A").map { it.id })
    }

    @Test
    fun applySyncStoresOthersWithoutDuplicates() = runTest {
        val s = store()
        s.append("P-B", rec("b1", "P-B"))
        val fromA = listOf(rec("a1", "P-A"), rec("a2", "P-A", fp = "fpX"))
        val lastSync = mapOf("P-A" to "2026-12-06T09:20:11Z", "P-B" to "2026-12-06T09:31:02Z")

        s.applySync("P-B", listOf("b1"), fromA, cursor = 19, lastSync = lastSync)
        // Powtórka tej samej odpowiedzi (np. zerwane połączenie) nic nie dubluje.
        s.applySync("P-B", listOf("b1"), fromA + rec("b1", "P-B"), cursor = 19, lastSync = lastSync)

        val r = store()
        assertEquals(listOf("b1", "a1", "a2"), r.records("P-B").map { it.id })
        assertTrue(r.pending("P-B").isEmpty())
        val st = r.syncState("P-B")
        assertEquals(19, st.cursor)
        assertEquals("2026-12-06T09:20:11Z", st.lastSync["P-A"])
    }

    @Test
    fun cursorNeverGoesBack() = runTest {
        val s = store()
        s.applySync("P-A", emptyList(), emptyList(), cursor = 10, lastSync = emptyMap())
        s.applySync("P-A", emptyList(), emptyList(), cursor = 4, lastSync = emptyMap())
        assertEquals(10, store().syncState("P-A").cursor)
    }

    @Test
    fun settingsSurviveRestart() = runTest {
        assertNull(store().settings().selectedPoint)
        store().setSelectedPoint("P-B")
        store().setServerUrl(" http://192.168.43.10:8000 ")
        val s = store().settings()
        assertEquals("P-B", s.selectedPoint)
        assertEquals("http://192.168.43.10:8000", s.serverUrl)
    }

    @Test
    fun skipsCorruptedLine() = runTest {
        store().append("P-A", rec("r1", "P-A"))
        fs.appendingSink(dir / "records-P-A.jsonl").use { sink ->
            okio.Buffer().writeUtf8("{\"id\":\"r2\",\"point_").also { sink.write(it, it.size) }
        }
        assertEquals(listOf("r1"), store().records("P-A").map { it.id })
    }

    @Test
    fun appendAfterCorruptedLineIsNotLost() = runTest {
        store().append("P-A", rec("r1", "P-A"))
        fs.appendingSink(dir / "records-P-A.jsonl").use { sink ->
            okio.Buffer().writeUtf8("{\"id\":\"r2\",\"point_").also { sink.write(it, it.size) }
        }
        store().append("P-A", rec("r3", "P-A"))
        assertEquals(listOf("r1", "r3"), store().records("P-A").map { it.id })
    }

    @Test
    fun rejectsUnsafePointId() = runTest {
        assertFailsWith<IllegalArgumentException> { store().records("../x") }
    }
}
