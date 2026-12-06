// LoRa/SMS: automatyczna wysyłka własnych rekordów SMS-em co 30 minut na numer drugiego punktu (SEND_SMS na Androidzie).
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.runtime.Composable
import eu.europa.ec.euidi.verifier.aid.SmsSendResult

internal interface SmsAutoSend {
    /** false = platforma bez wysyłki SMS z aplikacji (iOS). */
    val supported: Boolean

    /** Włączona, z numerem i z uprawnieniem. */
    val enabled: Boolean

    /** Numer drugiego punktu (na jednym telefonie z profilami A/B: własny numer). */
    val number: String

    /** Zapisuje numer i włącza automat co 30 minut; pyta o uprawnienie, jeśli trzeba. */
    fun enable(number: String)

    fun disable()

    /** „Wyślij teraz”: niewysłane własne rekordy wybranego profilu. null = wyłączona albo nic do wysłania. */
    suspend fun sendPending(): SmsSendResult?
}

@Composable
internal expect fun rememberSmsAutoSend(): SmsAutoSend
