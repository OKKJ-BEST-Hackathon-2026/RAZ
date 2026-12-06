// LoRa/SMS: wysyłka tekstu paczki innymi aplikacjami (SMS, Meshtastic, komunikator) i schowek.
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.runtime.Composable

internal interface PacketTools {
    /** Otwiera aplikację SMS z gotową treścią. false = brak aplikacji SMS. */
    fun sms(text: String): Boolean

    /** Systemowe „Udostępnij” (Meshtastic, Signal, e-mail…). false = nie da się. */
    fun share(text: String): Boolean

    fun copy(text: String)

    /** Tekst ze schowka albo null. */
    fun paste(): String?
}

@Composable
internal expect fun rememberPacketTools(): PacketTools
