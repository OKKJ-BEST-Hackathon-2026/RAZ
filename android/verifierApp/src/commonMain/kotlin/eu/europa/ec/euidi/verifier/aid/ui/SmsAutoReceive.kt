// LoRa/SMS: przełącznik automatycznego odbioru paczek RAZ1 z SMS-ów (uprawnienie RECEIVE_SMS na Androidzie).
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.runtime.Composable

internal interface SmsAutoReceive {
    /** false = platforma bez odbioru SMS (iOS). */
    val supported: Boolean

    /** Uprawnienie przyznane: każdy SMS z paczką RAZ1 wczytuje się sam. */
    val enabled: Boolean

    /** Pyta o uprawnienie; po odmowie „nie pytaj ponownie” otwiera ustawienia aplikacji. */
    fun enable()
}

@Composable
internal expect fun rememberSmsAutoReceive(): SmsAutoReceive
