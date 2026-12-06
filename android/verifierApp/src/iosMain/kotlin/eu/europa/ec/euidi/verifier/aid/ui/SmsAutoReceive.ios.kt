package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberSmsAutoReceive(): SmsAutoReceive = object : SmsAutoReceive { // iOS nie daje aplikacjom SMS-ów
    override val supported = false
    override val enabled = false
    override fun enable() {}
    override fun enableByDefault() {}
}
