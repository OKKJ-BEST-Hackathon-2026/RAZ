// A3: moduł Koin naszego kodu (rejestrowany w core/di/KoinInit.kt, linia z „// AID:”).
package eu.europa.ec.euidi.verifier.aid

import org.koin.core.module.Module

/** Zależności pakietu aid; część zależna od platformy (katalog plików). */
internal expect fun aidModule(): Module
