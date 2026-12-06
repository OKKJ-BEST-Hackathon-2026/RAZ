// A8: tryb czytnika NFC (enableReaderMode) na czas ekranu e-dowodu; odczyt w wątku NFC.
package eu.europa.ec.euidi.verifier.aid.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.nfc.NfcAdapter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import eu.europa.ec.euidi.verifier.aid.EidException
import eu.europa.ec.euidi.verifier.aid.EidNfcReader
import eu.europa.ec.euidi.verifier.aid.Person
import eu.europa.ec.euidi.verifier.aid.PersonHolder

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@Composable
internal actual fun EidNfcEffect(
    can: String,
    active: Boolean,
    onReading: () -> Unit,
    onResult: (Result<Person>) -> Unit,
) {
    val activity = LocalContext.current.findActivity()
    val reading by rememberUpdatedState(onReading)
    val result by rememberUpdatedState(onResult)

    DisposableEffect(activity, active, can) {
        if (!active || activity == null) return@DisposableEffect onDispose { }
        val main = Handler(Looper.getMainLooper())
        val adapter = NfcAdapter.getDefaultAdapter(activity)
        when {
            adapter == null -> {
                main.post { result(Result.failure(EidException("Ten telefon nie ma NFC"))) }
                return@DisposableEffect onDispose { }
            }
            !adapter.isEnabled -> {
                main.post { result(Result.failure(EidException("Włącz NFC w ustawieniach telefonu"))) }
                return@DisposableEffect onDispose { }
            }
        }

        val callback = NfcAdapter.ReaderCallback { tag ->
            main.post { reading() }
            val outcome = runCatching {
                val mrz = EidNfcReader.read(tag, can)
                PersonHolder.fromMrz(mrz.primaryIdentifier, mrz.secondaryIdentifier, mrz.dateOfBirth).getOrThrow()
            }.recoverCatching { e ->
                throw if (e is EidException) e else EidException("Nie udało się odczytać dowodu. Spróbuj ponownie.")
            }
            main.post { result(outcome) }
        }
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
        val extras = Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 1000) }
        adapter.enableReaderMode(activity, callback, flags, extras)

        onDispose { runCatching { adapter.disableReaderMode(activity) } }
    }
}
