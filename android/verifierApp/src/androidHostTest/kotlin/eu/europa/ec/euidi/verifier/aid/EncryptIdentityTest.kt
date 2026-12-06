// OPS (docs/OPS_INTEGRACJA.md): RSA-OAEP-SHA256 z MGF1-SHA256 kluczem publicznym OPS.
// Długość 342 = 256 B (RSA-2048) w base64url bez „=”.
package eu.europa.ec.euidi.verifier.aid

import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncryptIdentityTest {

    /** Efemeryczna para RSA-2048 tylko na czas testu (nie zapisujemy jej). */
    private val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val testPublicB64u = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(keyPair.public.encoded)

    /** Odszyfrowanie dokładnie z parametrami serwera (ops.py): OAEP, SHA-256, MGF1-SHA256, bez etykiety. */
    private fun decryptLikeServer(idEnc: String, mgf1: MGF1ParameterSpec = MGF1ParameterSpec.SHA256): String {
        val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            keyPair.private,
            OAEPParameterSpec("SHA-256", "MGF1", mgf1, PSource.PSpecified.DEFAULT),
        )
        return cipher.doFinal(java.util.Base64.getUrlDecoder().decode(idEnc)).toString(Charsets.UTF_8)
    }

    @Test
    fun ciphertextIs342Base64UrlChars() {
        val enc = encryptIdentity(publicKeyB64u(), "Kowalska|Żółć", "Łucja", "1975-03-14")
        assertNotNull(enc)
        assertEquals(342, enc.length)
        assertTrue(enc.matches(Regex("[A-Za-z0-9_-]{342}")))
    }

    @Test
    fun serverCanDecryptWithMgf1Sha256() {
        val enc = encryptIdentity(testPublicB64u, "Kowalska|Żółć", "Łucja", "1975-03-14")!!
        // Dane bez normalizacji odcisku, polskie znaki zachowane, „|” w danych zamieniony na spację.
        assertEquals("Kowalska Żółć|Łucja|1975-03-14", decryptLikeServer(enc))
    }

    @Test
    fun notMgf1Sha1() {
        // Pułapka z dokumentu: domyślny Android używa MGF1-SHA1; wtedy serwer nic nie odszyfruje.
        val enc = encryptIdentity(testPublicB64u, "Nowak", "Anna", "1972-07-15")!!
        assertFailsWith<Exception> { decryptLikeServer(enc, MGF1ParameterSpec.SHA1) }
    }

    @Test
    fun randomizedEachTime() {
        // OAEP jest losowy: ten sam tekst daje inny szyfrogram (nie da się porównywać osób po id_enc).
        val a = encryptIdentity(testPublicB64u, "Nowak", "Anna", "1972-07-15")
        val b = encryptIdentity(testPublicB64u, "Nowak", "Anna", "1972-07-15")
        assertNotEquals(a, b)
    }

    @Test
    fun badKeyReturnsNull() {
        assertNull(encryptIdentity("not-a-key", "Kowalska", "Anna", "1975-03-14"))
    }

    /** Klucz z action.json, gdy B go wklei; inaczej efemeryczny testowy. */
    private fun publicKeyB64u(): String {
        val bundled = File("src/commonMain/composeResources/files/aid/action.json")
        val fromAction = AidConfig.parse(bundled.readText()).opsPublicKeyB64u
        return if (!fromAction.isNullOrBlank()) fromAction else testPublicB64u
    }
}
