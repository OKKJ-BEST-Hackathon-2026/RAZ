package eu.europa.ec.euidi.verifier.aid.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun rememberPacketTools(): PacketTools {
    val context = LocalContext.current
    return remember(context) { AndroidPacketTools(context) }
}

private class AndroidPacketTools(private val context: Context) : PacketTools {

    private val clipboard get() = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun start(intent: Intent): Boolean = try {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    // Bez uprawnienia SEND_SMS: użytkownik sam naciska „Wyślij” w aplikacji SMS.
    override fun sms(text: String): Boolean =
        start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")).putExtra("sms_body", text))

    override fun share(text: String): Boolean {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        return start(Intent.createChooser(send, "Wyślij paczkę RAZ1"))
    }

    override fun copy(text: String) {
        clipboard.setPrimaryClip(ClipData.newPlainText("RAZ1", text))
    }

    override fun paste(): String? =
        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
}
