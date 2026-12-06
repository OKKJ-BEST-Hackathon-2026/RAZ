// LoRa/SMS: po restarcie telefonu (i po aktualizacji aplikacji) automat SMS wraca sam, bez otwierania aplikacji.
// Tylko gdy automat jest włączony; wyłączony zostaje wyłączony.
package eu.europa.ec.euidi.verifier.aid

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

internal class AidSmsBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        if (AidSmsSender.autoOn(app)) AidSmsSender.schedule(app, force = true)
    }
}
