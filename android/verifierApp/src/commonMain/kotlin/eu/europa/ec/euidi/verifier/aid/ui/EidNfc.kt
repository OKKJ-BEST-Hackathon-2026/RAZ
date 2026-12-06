// A8: nasłuch NFC na ekranie e-dowodu; implementacja na platformie (Android: tryb czytnika NFC).
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.runtime.Composable
import eu.europa.ec.euidi.verifier.aid.Person

/**
 * Dopóki [active], telefon czeka na przyłożenie dowodu; odczytuje go kodem [can] i zwraca osobę.
 * [onReading] — dowód wykryty, trwa odczyt. Wywołania zwrotne na wątku UI.
 */
@Composable
internal expect fun EidNfcEffect(
    can: String,
    active: Boolean,
    onReading: () -> Unit,
    onResult: (Result<Person>) -> Unit,
)
