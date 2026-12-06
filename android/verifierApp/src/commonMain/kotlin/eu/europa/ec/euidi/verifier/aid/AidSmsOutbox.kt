// LoRa/SMS: automatyczna wysyłka. Część wspólna: które rekordy wysłać i w jakich SMS-ach.
// Wysyłka systemowa: androidMain/aid/AidSmsSender.kt. Opis: lora/WPIECIE.md.
package eu.europa.ec.euidi.verifier.aid

/** Jeden SMS do wysłania i identyfikatory rekordów, które w nim jadą. */
internal data class OutFrame(val text: String, val ids: List<String>)

/** Wynik jednej rundy wysyłki (bez treści i bez danych osobowych). */
internal data class SmsSendResult(
    val records: Int,
    val messages: Int,
    val failed: Int,
    val error: String?,
) {
    fun message(): String = when {
        failed == 0 -> "Wysłano SMS-em: ${recordsPl(records)} ($messages SMS)"
        records > 0 -> "Wysłano ${recordsPl(records)}, $failed SMS nie poszło ($error). Ponowię po powrocie na ekran startowy."
        else -> "Nie wysłano SMS-a: $error. Ponowię po powrocie na ekran startowy."
    }
}

internal object AidSmsOutbox {

    /**
     * Własne rekordy punktu [pointId], których jeszcze nie wysłano SMS-em ([sent]), pocięte na SMS-y.
     * Rekordy innych punktów (dopisane z paczek albo z serwera) nie wracają do nadawcy.
     */
    suspend fun frames(store: AidStore, action: Action, pointId: String, sent: Set<String>, created: String): List<OutFrame> {
        val todo = store.records(pointId).filter { it.pointId == pointId && it.id !in sent }
        if (todo.isEmpty()) return emptyList()
        return AidPacket.textFrames(action, pointId, todo, AidPacket.SMS_CHARS, created)
            .map { text -> OutFrame(text, AidPacket.fromText(action, text).records.map { it.id }) }
    }
}
