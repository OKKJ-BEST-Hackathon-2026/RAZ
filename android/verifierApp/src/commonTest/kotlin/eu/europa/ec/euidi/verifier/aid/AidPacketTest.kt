// LoRa/SMS: kodek RAZ1 musi dawać te same bajty co lora/compact.py (wektory: AidPacketVectors.kt).
package eu.europa.ec.euidi.verifier.aid

import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AidPacketTest {

    // Kopia shared/action.json (jak w AidEngineTest).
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

    @Serializable
    private data class Vector(
        val name: String,
        @kotlinx.serialization.SerialName("point_id") val pointId: String,
        val created: String? = null,
        val complete: Boolean,
        val records: List<AidRecord>,
        val text: String,
    )

    private val vectors = AidJson.decodeFromString<List<Vector>>(RAZ1_VECTORS_JSON)

    @Test
    fun encodesLikePython() {
        assertTrue(vectors.size >= 4)
        for (v in vectors) {
            val text = AidPacket.toText(AidPacket.encode(action, v.pointId, v.records, v.created, v.complete))
            assertEquals(v.text, text, v.name)
        }
    }

    @Test
    fun decodesPythonPackets() {
        for (v in vectors) {
            val p = AidPacket.fromText(action, v.text)
            assertEquals(v.pointId, p.pointId, v.name)
            assertEquals(v.complete, p.complete, v.name)
            assertEquals(v.records, p.records, v.name)
        }
    }

    @Test
    fun rejectsTamperedPacket() {
        val text = vectors.first().text
        val i = text.length - 10
        val flipped = text.substring(0, i) + (if (text[i] == 'A') 'B' else 'A') + text.substring(i + 1)
        assertFailsWith<AidPacketException> { AidPacket.fromText(action, flipped) }
    }

    @Test
    fun rejectsOtherAction() {
        val other = action.copy(actionId = "inna-akcja")
        assertFailsWith<AidPacketException> { AidPacket.fromText(other, vectors.first().text) }
    }

    @Test
    fun extractsPacketsFromPastedText() {
        val a = vectors[0].text
        val b = vectors[1].text
        val pasted = "Od: +48 600 000 000\n$a\n\nprzekazane: $b."
        assertEquals(listOf(a, b), AidPacket.extract(pasted))
    }

    @Test
    fun smsFramesFitAndRoundTrip() {
        val v = vectors.first { it.name == "wszystkie-rodzaje" }
        val frames = AidPacket.textFrames(action, v.pointId, v.records, AidPacket.SMS_CHARS)
        assertTrue(frames.size > 1)
        assertTrue(frames.all { it.length <= AidPacket.SMS_CHARS })
        val back = frames.flatMap { AidPacket.fromText(action, it).records }
        assertEquals(v.records.sortedBy { it.id }, back.sortedBy { it.id })
        assertEquals(RecordKind.VOID, AidPacket.fromText(action, frames.first()).records.first().kind)
    }

    @Test
    fun timeConversion() {
        assertEquals(0L, AidPacket.isoToEpoch("1970-01-01T00:00:00Z"))
        assertEquals(1_796_548_443L, AidPacket.isoToEpoch("2026-12-06T09:14:03Z"))
        assertEquals("2024-02-29T23:59:59Z", AidPacket.epochToIso(AidPacket.isoToEpoch("2024-02-29T23:59:59Z")))
        assertFailsWith<AidPacketException> { AidPacket.isoToEpoch("2026-02-31T00:00:00Z") }
        assertFailsWith<AidPacketException> { AidPacket.isoToEpoch("2026-12-06T09:14:03.5Z") }
    }
}
