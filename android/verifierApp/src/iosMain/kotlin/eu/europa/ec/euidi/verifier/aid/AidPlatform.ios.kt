// A1: actual dla iOS: nieużywane w projekcie (tylko Android), wymagane, by `expect` się kompilował.
package eu.europa.ec.euidi.verifier.aid

internal actual fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray = TODO("iOS nieużywany")

internal actual fun stripDiacritics(s: String): String = TODO("iOS nieużywany")

internal actual fun newUuid(): String = TODO("iOS nieużywany")

internal actual fun nowIso(): String = TODO("iOS nieużywany")

internal actual fun encryptIdentity(
    publicKeyB64u: String,
    family: String,
    given: String,
    birthDate: String,
): String? = null
