package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.runtime.Composable
import eu.europa.ec.euidi.verifier.aid.SmsSendResult

@Composable
internal actual fun rememberSmsAutoSend(): SmsAutoSend = object : SmsAutoSend { // iOS nie wysyła SMS-ów bez użytkownika
    override val supported = false
    override val enabled = false
    override val number = ""
    override fun enable(number: String) {}
    override fun disable() {}
    override suspend fun sendPending(): SmsSendResult? = null
}
