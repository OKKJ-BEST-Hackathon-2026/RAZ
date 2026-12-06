// LoRa/SMS: budzik co 30 minut (AidSmsSender.schedule) wysyła zaległe rekordy SMS-em, także przy zamkniętej aplikacji.
package eu.europa.ec.euidi.verifier.aid

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

internal class AidSmsAlarmReceiver : BroadcastReceiver(), KoinComponent {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        if (!AidSmsSender.autoOn(app)) return // automat wyłączony: nic nie wysyłamy i nie ustawiamy kolejnej rundy
        AidSmsSender.schedule(app, force = true) // następna runda (oba budziki od nowa)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val result = AidSmsSender.sendScheduled(app, get<AidStore>()) ?: return@launch // nic nie czekało
                withContext(Dispatchers.Main) { Toast.makeText(app, result.message(), Toast.LENGTH_LONG).show() }
            } catch (_: Exception) {
                // Następna próba za 30 minut; nie logujemy treści.
            } finally {
                pending.finish()
            }
        }
    }
}
