// LoRa/SMS: automatyczna wysyłka paczek RAZ1 przez SmsManager (uprawnienie SEND_SMS), bez otwierania Wiadomości.
// Rekord liczy się jako wysłany dopiero po potwierdzeniu od sieci; bez zasięgu zostaje na następną próbę.
// Zapamiętujemy tylko numer drugiego punktu i identyfikatory wysłanych rekordów (bez danych osobowych).
package eu.europa.ec.euidi.verifier.aid

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal object AidSmsSender {

    private const val PREFS = "aid_sms_outbox"
    private val mutex = Mutex()

    fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Wysyła SMS-em wszystkie własne, jeszcze niewysłane rekordy wybranego profilu na [number].
     * null = nie było czego wysłać.
     */
    suspend fun sendPending(context: Context, store: AidStore, number: String): SmsSendResult? = mutex.withLock {
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val action = AidConfig.action()
            val pointId = store.settings().selectedPoint?.takeIf { action.point(it) != null } ?: action.points.first().id
            val key = "sent-$pointId"
            val prefs = prefs(app)
            val sent = HashSet(prefs.getStringSet(key, emptySet()).orEmpty())
            val frames = AidSmsOutbox.frames(store, action, pointId, sent, nowIso())
            if (frames.isEmpty()) return@withContext null

            var records = 0
            var messages = 0
            var failed = 0
            var error: String? = null
            for (frame in frames) {
                val err = sendOne(app, number, frame.text)
                if (err == null) {
                    sent += frame.ids
                    prefs.edit().putStringSet(key, HashSet(sent)).apply()
                    records += frame.ids.size
                    messages++
                } else {
                    failed++
                    error = err
                }
            }
            SmsSendResult(records, messages, failed, error)
        }
    }

    private fun smsManager(context: Context): SmsManager =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()

    /** Wynik jednego SMS-a: [error] == null = sieć potwierdziła wysłanie. */
    private class Outcome(val error: String?)

    /** null = sieć potwierdziła wysłanie; inaczej opis błędu dla wolontariusza. */
    private suspend fun sendOne(app: Context, number: String, text: String): String? {
        val sentAction = "${app.packageName}.aid.SMS_SENT.${newUuid()}"
        // withTimeoutOrNull zwraca null tylko po przekroczeniu czasu (sukces to Outcome(null), nie null).
        val outcome = withTimeoutOrNull(60_000) {
            suspendCancellableCoroutine<Outcome> { cont ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) {
                        runCatching { app.unregisterReceiver(this) }
                        if (cont.isActive) cont.resume(Outcome(if (resultCode == Activity.RESULT_OK) null else errorText(resultCode)))
                    }
                }
                ContextCompat.registerReceiver(app, receiver, IntentFilter(sentAction), ContextCompat.RECEIVER_NOT_EXPORTED)
                cont.invokeOnCancellation { runCatching { app.unregisterReceiver(receiver) } }
                val sentIntent = PendingIntent.getBroadcast(
                    app, 0, Intent(sentAction).setPackage(app.packageName),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                )
                try {
                    smsManager(app).sendTextMessage(number, null, text, sentIntent, null)
                } catch (_: Exception) {
                    runCatching { app.unregisterReceiver(receiver) }
                    if (cont.isActive) cont.resume(Outcome("nie da się wysłać SMS-a (numer? uprawnienie?)"))
                }
            }
        }
        return if (outcome == null) "brak potwierdzenia od sieci" else outcome.error
    }

    private fun errorText(code: Int): String = when (code) {
        SmsManager.RESULT_ERROR_NO_SERVICE -> "brak zasięgu sieci komórkowej"
        SmsManager.RESULT_ERROR_RADIO_OFF -> "radio wyłączone (tryb samolotowy?)"
        SmsManager.RESULT_ERROR_NULL_PDU, SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "operator odrzucił SMS-a"
        else -> "błąd wysyłki SMS ($code)"
    }
}
