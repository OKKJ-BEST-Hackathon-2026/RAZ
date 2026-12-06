package eu.europa.ec.euidi.verifier.aid.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.europa.ec.euidi.verifier.presentation.component.utils.LifecycleEffect

private fun Context.smsGranted() =
    checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

@Composable
internal actual fun rememberSmsAutoReceive(): SmsAutoReceive {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.smsGranted()) }
    // Zapamiętane między uruchomieniami: domyślne pytanie tylko raz, potem przycisk (po odmowie → ustawienia).
    val prefs = remember { context.applicationContext.getSharedPreferences("aid_sms_inbox", Context.MODE_PRIVATE) }
    var asked by remember { mutableStateOf(prefs.getBoolean("asked", false)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
    }

    fun request() {
        asked = true
        prefs.edit().putBoolean("asked", true).apply()
        launcher.launch(Manifest.permission.RECEIVE_SMS)
    }
    // Po powrocie z ustawień aplikacji.
    LifecycleEffect(LocalLifecycleOwner.current, Lifecycle.Event.ON_RESUME) { granted = context.smsGranted() }

    return object : SmsAutoReceive {
        override val supported = true
        override val enabled get() = granted
        override fun enable() {
            if (!asked) {
                request()
            } else {
                // Po odmowie system może już nie pokazać pytania: wtedy ustawienia aplikacji → Uprawnienia → SMS.
                val settings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(settings) }
            }
        }

        override fun enableByDefault() {
            if (!granted && !asked) request()
        }
    }
}
