// A2: plik konfiguracji w zasobach aplikacji = shared/action.json i parsuje się.
// (Res.readBytes nie działa w teście na JVM bez urządzenia, więc czytamy pliki z dysku.)
package eu.europa.ec.euidi.verifier.aid

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class AidConfigTest {

    // Testy uruchamiane są z katalogu modułu verifierApp/.
    private val bundled = File("src/commonMain/composeResources/files/aid/action.json")
    private val shared = File("../../shared/action.json")

    @Test
    fun bundledCopyEqualsShared() {
        assertEquals(shared.readText(), bundled.readText(), "skopiuj shared/action.json do composeResources/files/aid/")
    }

    @Test
    fun bundledActionParses() {
        val a = AidConfig.parse(bundled.readText())
        assertEquals("powodz-demo", a.actionId)
        assertEquals(listOf("P-A", "P-B"), a.points.map { it.id })
        assertEquals(listOf("OSUSZACZ", "AGREGAT"), a.resources.map { it.code })
        // Ten sam klucz co w wektorach odcisku (FingerprintTest).
        assertEquals("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8", a.hmacKeyB64u)
    }
}
