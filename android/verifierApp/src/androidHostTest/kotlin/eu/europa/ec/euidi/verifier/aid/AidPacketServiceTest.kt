// LoRa/SMS: wydanie w punkcie A → paczka tekstowa → wczytanie w punkcie B → CZERWONY, bez serwera.
package eu.europa.ec.euidi.verifier.aid

import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalTime::class)
class AidPacketServiceTest {

    private val fs = FileSystem.SYSTEM
    private val dir: Path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "aid-packet-test-${newUuid()}"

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

    private val fp = "1n4qMAH1oJXtyq6ErZRRbQ" // Kowalski Jan 1960-02-01 (shared/fp_vectors.json)

    @Test
    fun packetFromAMakesBRed() = runTest {
        val store = AidStore(fs, dir)
        val now = Instant.parse("2026-12-06T10:00:00Z")
        val engine = AidEngine(store, action = { action }, now = { now })
        val service = AidPacketService(store, action = { action })

        engine.issue("P-A", fp, "OSUSZACZ", IdSource.EUDI)
        val sms = service.export("P-A", AidPacket.SMS_CHARS)
        assertEquals(1, sms.size)
        assertTrue(sms.single().length <= AidPacket.SMS_CHARS)

        // B przed paczką: ZIELONY (nic nie wie o A).
        assertIs<Decision.Green>(engine.evaluate("P-B", fp).first { it.resource.code == "OSUSZACZ" }.decision)

        val result = service.import("P-B", "SMS od A:\n${sms.single()}")
        assertEquals(1, result.newRecords)
        assertEquals(listOf("P-A"), result.fromPoints)
        assertTrue(result.errors.isEmpty())

        val red = engine.evaluate("P-B", fp).first { it.resource.code == "OSUSZACZ" }.decision
        assertIs<Decision.Red>(red)
        assertEquals("P-A", red.pointId)

        // Powtórka tej samej paczki niczego nie dubluje, kursor i świeżość bez zmian.
        assertEquals(0, service.import("P-B", sms.single()).newRecords)
        assertEquals(1, store.records("P-B").size)
        assertTrue(store.syncState("P-B").lastSync.isEmpty())
    }

    @Test
    fun ownPacketIsSkipped() = runTest {
        val store = AidStore(fs, dir)
        val engine = AidEngine(store, action = { action })
        val service = AidPacketService(store, action = { action })
        engine.issue("P-A", fp, "OSUSZACZ", IdSource.EUDI)

        val result = service.import("P-A", service.export("P-A", AidPacket.MESHTASTIC_CHARS).joinToString("\n"))
        assertEquals(1, result.ownSkipped)
        assertEquals(0, result.newRecords)
    }
}
