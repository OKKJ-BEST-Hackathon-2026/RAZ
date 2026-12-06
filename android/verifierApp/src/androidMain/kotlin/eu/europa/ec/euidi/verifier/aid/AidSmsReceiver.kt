// LoRa/SMS: odbiornik SMS (uprawnienie RECEIVE_SMS). Bierze tylko treści z paczką RAZ1, resztę pomija.
// Niczego nie loguje: treść SMS-ów zostaje w aplikacji Wiadomości, my zapisujemy tylko rekordy z paczki.
package eu.europa.ec.euidi.verifier.aid

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

internal class AidSmsReceiver : BroadcastReceiver(), KoinComponent {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        // Długi SMS przychodzi w częściach: sklejamy części od tego samego nadawcy.
        val text = messages.groupBy { it.originatingAddress }.values
            .map { parts -> parts.joinToString("") { it.messageBody.orEmpty() } }
            .filter { AidPacket.PREFIX in it }
            .joinToString("\n")
        if (text.isEmpty()) return

        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val result = AidSmsInbox.receive(get<AidStore>(), text) ?: return@launch
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, result.message(), Toast.LENGTH_LONG).show()
                }
            } catch (_: Exception) {
                // Uszkodzony SMS nie może wyłożyć aplikacji; nie logujemy treści.
            } finally {
                pending.finish()
            }
        }
    }
}
