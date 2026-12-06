// A1: actual dla Androida: javax.crypto.Mac, java.text.Normalizer (docs/PODZIAL_PRACY.md)
package eu.europa.ec.euidi.verifier.aid

import java.security.KeyFactory
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.text.Normalizer
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

private val COMBINING_MARKS = Regex("\\p{Mn}+")

internal actual fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
}

internal actual fun stripDiacritics(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFKD).replace(COMBINING_MARKS, "")

internal actual fun newUuid(): String = UUID.randomUUID().toString()

internal actual fun nowIso(): String = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()

internal actual fun encryptIdentity(
    publicKeyB64u: String,
    family: String,
    given: String,
    birthDate: String,
): String? = runCatching {
    val key = KeyFactory.getInstance("RSA")
        .generatePublic(X509EncodedKeySpec(java.util.Base64.getUrlDecoder().decode(padB64u(publicKeyB64u))))
    val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
    // Jawne MGF1-SHA256. Bez OAEPParameterSpec Android użyje MGF1-SHA1 i serwer nic nie odszyfruje.
    cipher.init(
        Cipher.ENCRYPT_MODE,
        key,
        OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT),
    )
    val plain = listOf(family, given, birthDate).joinToString("|") { it.replace('|', ' ') }
    java.util.Base64.getUrlEncoder().withoutPadding()
        .encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
}.getOrNull()

/** base64url w action.json jest bez „=”, a java.util.Base64.getUrlDecoder wymaga paddingu. */
private fun padB64u(s: String): String = s + "=".repeat((4 - s.length % 4) % 4)
