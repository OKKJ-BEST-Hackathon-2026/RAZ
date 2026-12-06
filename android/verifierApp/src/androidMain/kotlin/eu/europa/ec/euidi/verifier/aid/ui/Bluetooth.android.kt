package eu.europa.ec.euidi.verifier.aid.ui

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun rememberBluetoothCheck(): () -> Boolean? {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        {
            // isEnabled nie wymaga uprawnienia BLUETOOTH_CONNECT.
            runCatching {
                (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled
            }.getOrNull()
        }
    }
}
