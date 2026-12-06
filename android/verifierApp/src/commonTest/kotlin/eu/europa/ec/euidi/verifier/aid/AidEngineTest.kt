// A4: reguła decyzji KONTRAKTY §6: ZIELONY / CZERWONY / ŻÓŁTY (bez plików).
package eu.europa.ec.euidi.verifier.aid

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalTime::class)
class AidEngineTest {

    private val action = Action(
        actionId = "powodz-demo",
        hmacKeyB64u = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8",
        token = "demo-token",
        points = listOf(Point("P-A", "OPS Lądek", "OPS"), Point("P-B", "Caritas Stronie", "CARITAS")),
        resources = listOf(
            Resource("OSUSZACZ", "Osuszacz", limit = 1),
            Resource("AGREGAT", "Agregat", limit = 1, expensive = true, maxAgeH = 6),
        ),
    )
    private val osuszacz = action.resource("OSUSZACZ")!!
    private val agregat = action.resource("AGREGAT")!!
    private val now = Instant.parse("2026-12-06T12:00:00Z")

    private fun rec(
        id: String, point: String, kind: RecordKind = RecordKind.ISSUE, fp: String = "fpA",
        resource: String = "OSUSZACZ", ts: String = "2026-12-06T09:14:03Z", ref: String? = null,
    ) = AidRecord(id, point, kind, ref, fp, resource, IdSource.EUDI, ts)

    private fun decide(
        records: List<AidRecord>, resource: Resource = osuszacz, point: String = "P-B",
        lastSync: Map<String, String> = emptyMap(), fp: String = "fpA",
    ) = DecisionRules.decide(action, point, records, lastSync, fp, resource, now)

    @Test
    fun greenWhenNothingIssued() {
        assertEquals(Decision.Green, decide(emptyList()))
    }

    @Test
    fun redAfterIssueInOtherPointWithOrgAndTime() {
        val d = decide(listOf(rec("a1", "P-A")))
        assertEquals(Decision.Red("P-A", "OPS", "2026-12-06T09:14:03Z"), d)
    }

    @Test
    fun otherPersonOrResourceStaysGreen() {
        val records = listOf(rec("a1", "P-A", fp = "fpX"), rec("a2", "P-A", resource = "AGREGAT"))
        assertEquals(Decision.Green, decide(records))
    }

    @Test
    fun reservationCountsTowardsLimit() {
        // CZERWONY, ale z informacją, że to rezerwacja (napis „Zarezerwowano”, nie „Wydano”).
        assertEquals(Decision.Red("P-A", "OPS", "2026-12-06T09:14:03Z", RecordKind.RESERVE),
            decide(listOf(rec("a1", "P-A", kind = RecordKind.RESERVE))))
    }

    @Test
    fun redKindIsFromLatestActiveRecord() {
        val big = action.copy(resources = listOf(osuszacz.copy(limit = 2)))
        val records = listOf(
            rec("b1", "P-B", kind = RecordKind.RESERVE, ts = "2026-12-06T08:00:00Z"),
            rec("a1", "P-A", kind = RecordKind.ISSUE, ts = "2026-12-06T10:30:00Z"),
        )
        val d = DecisionRules.decide(big, "P-B", records, emptyMap(), "fpA", big.resources[0], now)
        assertEquals(RecordKind.ISSUE, (d as Decision.Red).kind)
    }

    @Test
    fun voidRemovesRecord() {
        val records = listOf(rec("a1", "P-A"), rec("v1", "P-A", kind = RecordKind.VOID, ref = "a1"))
        assertEquals(Decision.Green, decide(records))
    }

    @Test
    fun redShowsLatestActive() {
        val big = action.copy(resources = listOf(osuszacz.copy(limit = 2)))
        val records = listOf(
            rec("b1", "P-B", ts = "2026-12-06T08:00:00Z"),
            rec("a1", "P-A", ts = "2026-12-06T10:30:00Z"),
        )
        val d = DecisionRules.decide(big, "P-B", records, emptyMap(), "fpA", big.resources[0], now)
        assertEquals(Decision.Red("P-A", "OPS", "2026-12-06T10:30:00Z"), d)
    }

    @Test
    fun expensiveYellowWhenOtherPointNeverSeen() {
        assertEquals(Decision.Yellow("P-A", null), decide(emptyList(), resource = agregat))
    }

    @Test
    fun expensiveYellowWhenDataTooOld() {
        val seen = mapOf("P-A" to "2026-12-06T05:59:59Z") // 6 h 0 min 1 s temu
        assertEquals(Decision.Yellow("P-A", "2026-12-06T05:59:59Z"),
            decide(emptyList(), resource = agregat, lastSync = seen))
    }

    @Test
    fun expensiveGreenWhenDataFresh() {
        val seen = mapOf("P-A" to "2026-12-06T09:00:00Z") // 3 h temu
        assertEquals(Decision.Green, decide(emptyList(), resource = agregat, lastSync = seen))
    }

    @Test
    fun redBeatsYellow() {
        val d = decide(listOf(rec("b1", "P-B", resource = "AGREGAT")), resource = agregat)
        assertEquals(Decision.Red("P-B", "CARITAS", "2026-12-06T09:14:03Z"), d)
    }

    @Test
    fun cheapResourceIgnoresStaleness() {
        assertEquals(Decision.Green, decide(emptyList(), resource = osuszacz))
    }

    @Test
    fun personDisplayNameAndNoPiiInToString() {
        val p = Person("Kowalski", "Jan Maria", "1960-02-01", IdSource.MANUAL)
        assertEquals("Jan K.", p.displayName)
        assertEquals("Person(source=MANUAL)", p.toString())
    }
}
