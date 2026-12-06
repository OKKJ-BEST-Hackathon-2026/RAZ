// LoRa/SMS: automatyczny odbiór. SMS z A wczytuje się do B (CZERWONY), zwykły SMS i podróbka nic nie zmieniają.
package eu.europa.ec.euidi.verifier.aid

import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AidSmsInboxTest {

    private val fs = FileSystem.SYSTEM
    private val dir: Path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "aid-sms-test-${newUuid()}"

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
    fun smsFromAGoesToBOnSamePhone() = runTest {
        val store = AidStore(fs, dir)
        val engine = AidEngine(store, action = { action })
        engine.issue("P-A", fp, "OSUSZACZ", IdSource.EUDI)
        val sms = AidPacketService(store) { action }.export("P-A", AidPacket.SMS_CHARS).single()

        val r = assertNotNull(AidSmsInbox.receive(store, sms, action))
        assertEquals(1, r.newRecords)
        assertEquals(listOf("OPS"), r.fromOrgs)
        assertEquals("SMS RAZ1: dopisano 1 rekord z OPS", r.message())
        assertIs<Decision.Red>(engine.evaluate("P-B", fp).first { it.resource.code == "OSUSZACZ" }.decision)
        assertEquals(1, store.records("P-A").size) // A nie dubluje własnego rekordu

        // Ten sam SMS drugi raz: nic nowego.
        assertEquals(0, assertNotNull(AidSmsInbox.receive(store, sms, action)).newRecords)
        assertEquals(1, store.records("P-B").size)
    }

    @Test
    fun ordinarySmsIsIgnored() = runTest {
        val store = AidStore(fs, dir)
        assertNull(AidSmsInbox.receive(store, "Twój kod do banku: 123456", action))
        assertTrue(store.records("P-B").isEmpty())
    }

    @Test
    fun forgedSmsIsRejected() = runTest {
        val store = AidStore(fs, dir)
        val engine = AidEngine(store, action = { action })
        engine.issue("P-A", fp, "OSUSZACZ", IdSource.EUDI)
        val sms = AidPacketService(store) { action }.export("P-A", AidPacket.SMS_CHARS).single()
        val i = sms.length / 2
        val forged = sms.substring(0, i) + (if (sms[i] == 'A') 'B' else 'A') + sms.substring(i + 1)

        val r = assertNotNull(AidSmsInbox.receive(store, forged, action))
        assertEquals(0, r.newRecords)
        assertTrue(r.rejected > 0)
        assertTrue(store.records("P-B").isEmpty())
        assertIs<Decision.Green>(engine.evaluate("P-B", fp).first { it.resource.code == "OSUSZACZ" }.decision)
    }
}
