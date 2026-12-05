// A1: actual dla Androida: javax.crypto.Mac, java.text.Normalizer (docs/PODZIAL_PRACY.md)
package eu.europa.ec.euidi.verifier.aid

import java.text.Normalizer
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.crypto.Mac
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
