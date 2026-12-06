// Dodatek: sprawdzenie Bluetooth przed skanem portfela (połączenie z portfelem idzie po BLE;
// tryb samolotowy wyłącza Bluetooth, a biblioteka UE zgłasza wtedy tylko „Error”).
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.runtime.Composable

/** Zwraca funkcję: true = Bluetooth włączony, false = wyłączony, null = nie da się sprawdzić. */
@Composable
internal expect fun rememberBluetoothCheck(): () -> Boolean?
