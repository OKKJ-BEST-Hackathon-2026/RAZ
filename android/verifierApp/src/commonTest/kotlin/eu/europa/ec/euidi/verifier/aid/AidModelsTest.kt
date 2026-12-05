// A2: parsowanie konfiguracji i rekordów zgodnie z KONTRAKTY §3.
package eu.europa.ec.euidi.verifier.aid

import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AidModelsTest {

    // Kopia shared/action.json (stan 5.12).
    private val actionJson = """
        {
          "action_id": "powodz-demo",
          "action_name": "Powódź 2026, gmina X (demo)",
          "hmac_key_b64u": "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8",
          "token": "demo-token",
          "points": [
            {"id": "P-A", "name": "OPS Lądek", "org": "OPS"},
            {"id": "P-B", "name": "Caritas Stronie", "org": "CARITAS"}
          ],
          "resources": [
            {"code": "OSUSZACZ", "name": "Osuszacz", "limit": 1, "expensive": false},
            {"code": "AGREGAT", "name": "Agregat", "limit": 1, "expensive": true, "max_age_h": 6}
          ]
        }
    """.trimIndent()

    @Test
    fun parsesAction() {
        val a = AidJson.decodeFromString<Action>(actionJson)
        assertEquals("powodz-demo", a.actionId)
        assertEquals(32, a.hmacKey.size)
        assertEquals("CARITAS", a.point("P-B")?.org)
        assertEquals(6, a.resource("AGREGAT")?.maxAgeH)
        assertNull(a.resource("OSUSZACZ")?.maxAgeH)
        assertTrue(a.resource("AGREGAT")!!.expensive)
    }

    @Test
    fun recordRoundTripMatchesContract() {
        val line = """{"id":"u1","point_id":"P-A","kind":"ISSUE","ref":null,"fp":"1n4qMAH1oJXtyq6ErZRRbQ",""" +
            """"resource":"OSUSZACZ","source":"EUDI","device_ts":"2026-12-06T09:14:03Z"}"""
        val r = AidJson.decodeFromString<AidRecord>(line)
        assertEquals(RecordKind.ISSUE, r.kind)
        assertEquals(IdSource.EUDI, r.source)
        assertEquals("P-A", r.pointId)

        val out = AidJson.encodeToString(r)
        assertEquals(AidJson.parseToJsonElement(line), AidJson.parseToJsonElement(out))
        assertTrue("ref" in AidJson.parseToJsonElement(out).jsonObject)
    }

    @Test
    fun ignoresUnknownFields() {
        val line = """{"id":"u2","point_id":"P-B","kind":"VOID","ref":"u1","fp":"x","resource":"OSUSZACZ",""" +
            """"source":"MANUAL","device_ts":"2026-12-06T09:20:00Z","server_seq":7}"""
        assertEquals("u1", AidJson.decodeFromString<AidRecord>(line).ref)
    }
}
