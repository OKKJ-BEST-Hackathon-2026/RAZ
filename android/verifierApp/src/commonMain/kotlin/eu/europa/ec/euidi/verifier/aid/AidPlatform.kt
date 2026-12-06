// A1: funkcje zależne od platformy (docs/PODZIAL_PRACY.md, KONTRAKTY §4).
// Tylko to, czego nie ma w czystym Kotlinie; logika odcisku jest wspólna (Fingerprint.kt).
package eu.europa.ec.euidi.verifier.aid

/** HMAC-SHA256(key, data) → 32 bajty. */
internal expect fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray

/** NFKD i usunięcie znaków łączących (jak `unicodedata.combining` w shared/fp.py). */
internal expect fun stripDiacritics(s: String): String

/** Losowy UUID v4, małe litery, z myślnikami. */
internal expect fun newUuid(): String

/** Bieżący czas UTC jako ISO-8601 z sekundami i „Z”, np. 2026-12-06T09:14:03Z. */
internal expect fun nowIso(): String

/**
 * RSA-OAEP-SHA256 (MGF1-SHA256) tekstu „NAZWISKO|IMIĘ|RRRR-MM-DD” kluczem publicznym OPS
 * → base64url bez „=”. Tekst jawny bez normalizacji odcisku. `null`, gdy klucza nie da się użyć.
 */
internal expect fun encryptIdentity(
    publicKeyB64u: String,
    family: String,
    given: String,
    birthDate: String,
): String?
