package eu.europa.ec.euidi.verifier.aid.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.europa.ec.euidi.verifier.aid.AidSmsSender
import eu.europa.ec.euidi.verifier.aid.AidStore
import eu.europa.ec.euidi.verifier.aid.SmsSendResult
import eu.europa.ec.euidi.verifier.presentation.component.utils.LifecycleEffect
import org.koin.compose.koinInject

private fun Context.sendGranted() =
    checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

@Composable
internal actual fun rememberSmsAutoSend(): SmsAutoSend {
    val context = LocalContext.current
    val store = koinInject<AidStore>()
    val prefs = remember { AidSmsSender.prefs(context) }
    var savedNumber by remember { mutableStateOf(prefs.getString("number", "").orEmpty()) }
    var on by remember { mutableStateOf(prefs.getBoolean("on", false)) }
    var granted by remember { mutableStateOf(context.sendGranted()) }

    fun switch(value: Boolean) {
        on = value
        prefs.edit().putBoolean("on", value).apply()
        if (value) AidSmsSender.schedule(context) else AidSmsSender.cancel(context)
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (ok) switch(true)
    }
    LifecycleEffect(LocalLifecycleOwner.current, Lifecycle.Event.ON_RESUME) { granted = context.sendGranted() }
    // Budzik znika po restarcie telefonu: przy otwarciu aplikacji ustawiamy go ponownie (bez zerowania odliczania).
    val active = on && granted && savedNumber.isNotBlank()
    LaunchedEffect(active) { if (active) AidSmsSender.schedule(context) }

    return object : SmsAutoSend {
        override val supported = true
        override val enabled get() = on && granted && savedNumber.isNotBlank()
        override val number get() = savedNumber

        override fun enable(number: String) {
            val n = number.filter { it.isDigit() || it == '+' }
            if (n.isEmpty()) return
            savedNumber = n
            prefs.edit().putString("number", n).apply()
            if (granted) switch(true) else launcher.launch(Manifest.permission.SEND_SMS)
        }

        override fun disable() = switch(false)

        override suspend fun sendPending(): SmsSendResult? =
            if (enabled) AidSmsSender.sendPending(context, store, savedNumber) else null
    }
}
