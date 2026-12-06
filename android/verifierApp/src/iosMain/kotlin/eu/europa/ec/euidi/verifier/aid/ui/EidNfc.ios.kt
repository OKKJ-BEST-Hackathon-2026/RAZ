// A8: iOS nieużywany: brak odczytu NFC.
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import eu.europa.ec.euidi.verifier.aid.Person

@Composable
internal actual fun EidNfcEffect(
    can: String,
    active: Boolean,
    onReading: () -> Unit,
    onResult: (Result<Person>) -> Unit,
) {
    LaunchedEffect(active) {
        if (active) onResult(Result.failure(IllegalStateException("NFC niedostępne na iOS")))
    }
}
