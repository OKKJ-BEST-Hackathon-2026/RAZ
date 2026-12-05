// A4: ścieżka z demo na prawdziwym zapisie: portfel w A → Wydaj → wpis ręczny tej samej osoby → CZERWONY.
package eu.europa.ec.euidi.verifier.aid

import kotlinx.coroutines.test.runTest
import okio.FileSystem
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalTime::class)
class AidEngineFlowTest {

    private val fs = FileSystem.SYSTEM
    private val dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "aid-engine-test-${newUuid()}"
    private val action = AidConfig.parse(File("src/commonMain/composeResources/files/aid/action.json").readText())

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir)

    private fun engine(store: AidStore = AidStore(fs, dir)) =
        AidEngine(store, action = { action }, now = { Instant.parse("2026-12-06T12:00:00Z") })

    private val wallet = Person("Żółć-Ślązak", "Łukasz", "1985-12-31", IdSource.EUDI)
    private val manual = Person("zolc slazak", "lukasz", "1985-12-31", IdSource.MANUAL)

    private suspend fun AidEngine.osuszacz(point: String, p: Person) =
        evaluate(point, fingerprint(p)).first { it.resource.code == "OSUSZACZ" }.decision

    @Test
    fun walletThenManualSamePersonIsRed() = runTest {
        val e = engine()
        assertEquals(Decision.Green, e.osuszacz("P-A", wallet))

        val fp = e.fingerprint(wallet)
        val r = e.issue("P-A", fp, "OSUSZACZ", IdSource.EUDI)
        assertEquals("xWZ_nr7YnCSQXch4YXHIQQ", r.fp) // wektor „portfel-polskie”

        // Ta sama osoba, inna pisownia, wpis ręczny w tym samym punkcie, po „restarcie”.
        val d = engine().osuszacz("P-A", manual)
        assertIs<Decision.Red>(d)
        assertEquals("OPS", d.org)
    }

    @Test
    fun otherProfileDoesNotKnowBeforeSync() = runTest {
        val e = engine()
        e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI)
        // Punkt B nic nie wie: to jest problem, który pokazujemy w demo.
        assertEquals(Decision.Green, e.osuszacz("P-B", manual))
    }

    @Test
    fun issueRefusedWhenRed() = runTest {
        val e = engine()
        val fp = e.fingerprint(wallet)
        e.issue("P-A", fp, "OSUSZACZ", IdSource.EUDI)
        assertFailsWith<IllegalStateException> { e.issue("P-A", fp, "OSUSZACZ", IdSource.MANUAL) }
        assertEquals(1, AidStore(fs, dir).records("P-A").size)
    }

    @Test
    fun yellowAllowsOnlyReserve() = runTest {
        val e = engine()
        val fp = e.fingerprint(wallet)
        assertFailsWith<IllegalStateException> { e.issue("P-A", fp, "AGREGAT", IdSource.EUDI) }
        val r = e.reserve("P-A", fp, "AGREGAT", IdSource.EUDI)
        assertEquals(RecordKind.RESERVE, r.kind)
    }

    @Test
    fun voidMakesGreenAgain() = runTest {
        val e = engine()
        val fp = e.fingerprint(wallet)
        val r = e.issue("P-A", fp, "OSUSZACZ", IdSource.EUDI)
        e.void("P-A", r)
        assertEquals(Decision.Green, e.osuszacz("P-A", wallet))
    }

    @Test
    fun storedRecordHasNoPersonalData() = runTest {
        val e = engine()
        e.issue("P-A", e.fingerprint(wallet), "OSUSZACZ", IdSource.EUDI)
        val text = fs.read(dir / "records-P-A.jsonl") { readUtf8() }.uppercase()
        for (s in listOf("ŻÓŁĆ", "ZOLC", "ŁUKASZ", "LUKASZ", "1985")) {
            assertEquals(false, s in text, "w pliku jest: $s")
        }
    }
}
