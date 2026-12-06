// LoRa/SMS: automatyczna wysyłka. Idą tylko własne, jeszcze niewysłane rekordy; SMS z A wczytany w B daje CZERWONY.
package eu.europa.ec.euidi.verifier.aid

import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AidSmsOutboxTest {

    private val fs = FileSystem.SYSTEM
    private val dir: Path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "aid-outbox-test-${newUuid()}"

    @AfterTest
    fun cleanUp() = fs.deleteRecursively(dir)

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

    private val fpJan = "1n4qMAH1oJXtyq6ErZRRbQ" // Kowalski Jan 1960-02-01 (shared/fp_vectors.json)
    private val created = "2026-12-06T10:00:00Z"

    @Test
    fun sendsOnlyOwnUnsentRecordsAndBTurnsRed() = runTest {
        val store = AidStore(fs, dir)
        val engine = AidEngine(store, action = { action })
        engine.issue("P-A", fpJan, "OSUSZACZ", IdSource.EUDI)
        // Rekord B dopisany do profilu A (np. z serwera): nie może wrócić SMS-em z A.
        val fromB = AidRecord(id = newUuid(), pointId = "P-B", kind = RecordKind.ISSUE, fp = fpJan, resource = "AGREGAT", source = IdSource.MANUAL, deviceTs = created)
        store.applySync("P-A", emptyList(), listOf(fromB), store.syncState("P-A").cursor, emptyMap())
        assertEquals(2, store.records("P-A").size)

        val first = AidSmsOutbox.frames(store, action, "P-A", emptySet(), created)
        assertEquals(1, first.size)
        val ids = first.single().ids
        assertEquals(store.records("P-A").filter { it.pointId == "P-A" }.map { it.id }, ids)
        assertTrue(first.single().text.length <= AidPacket.SMS_CHARS)

        // Po wysłaniu nic nie zostaje do wysłania.
        assertTrue(AidSmsOutbox.frames(store, action, "P-A", ids.toSet(), created).isEmpty())

        // Drugi telefon (profil B) odbiera ten SMS: CZERWONY dla osuszacza.
        assertNotNull(AidSmsInbox.receive(store, first.single().text, action))
        assertIs<Decision.Red>(engine.evaluate("P-B", fpJan).first { it.resource.code == "OSUSZACZ" }.decision)
    }

    @Test
    fun manyRecordsSplitIntoSmsWithAllIds() = runTest {
        val store = AidStore(fs, dir)
        repeat(7) { store.append("P-A", AidRecord(id = newUuid(), pointId = "P-A", kind = RecordKind.ISSUE, fp = fpJan, resource = "OSUSZACZ", source = IdSource.MANUAL, deviceTs = created)) }

        val frames = AidSmsOutbox.frames(store, action, "P-A", emptySet(), created)
        assertTrue(frames.size > 1)
        assertTrue(frames.all { it.text.length <= AidPacket.SMS_CHARS })
        assertEquals(store.records("P-A").map { it.id }.toSet(), frames.flatMap { it.ids }.toSet())
        assertEquals("Wysłano SMS-em: 7 rekordów (${frames.size} SMS)", SmsSendResult(7, frames.size, 0, null).message())
    }
}
