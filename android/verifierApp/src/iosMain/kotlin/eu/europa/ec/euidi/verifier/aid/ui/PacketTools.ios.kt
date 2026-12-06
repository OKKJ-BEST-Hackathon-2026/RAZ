package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberPacketTools(): PacketTools = object : PacketTools { // iOS nieużywany
    override fun sms(text: String) = false
    override fun share(text: String) = false
    override fun copy(text: String) {}
    override fun paste(): String? = null
}
