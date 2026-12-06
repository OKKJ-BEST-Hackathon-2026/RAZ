// A8: „Przyłóż e-dowód” (KONTRAKTY §2.3): CAN (6 cyfr z przodu dowodu) → przyłożenie → wynik.
// CAN tylko w pamięci ekranu; nie zapisujemy go ani nie logujemy.
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import eu.europa.ec.euidi.verifier.aid.PersonHolder
import eu.europa.ec.euidi.verifier.presentation.component.content.ContentScreen
import eu.europa.ec.euidi.verifier.presentation.component.content.ImePaddingConfig
import eu.europa.ec.euidi.verifier.presentation.component.content.ScreenNavigateAction
import eu.europa.ec.euidi.verifier.presentation.component.content.ToolbarConfig
import eu.europa.ec.euidi.verifier.presentation.navigation.NavItem

internal fun NavGraphBuilder.aidEidScreen(navController: NavController) {
    composable<NavItem.AidEid> { EidScreen(navController) }
}

private enum class EidPhase { ENTER_CAN, WAITING, READING }

@Composable
internal fun EidScreen(navController: NavController) {
    var can by remember { mutableStateOf("") } // bez rememberSaveable
    var phase by remember { mutableStateOf(EidPhase.ENTER_CAN) }
    var error by remember { mutableStateOf<String?>(null) }

    EidNfcEffect(
        can = can,
        active = phase != EidPhase.ENTER_CAN,
        onReading = { phase = EidPhase.READING },
        onResult = { r ->
            r.onSuccess { person ->
                PersonHolder.set(person)
                navController.navigate(NavItem.AidResult) { popUpTo(NavItem.AidHome) }
            }.onFailure {
                error = it.message ?: "Nie udało się odczytać dowodu"
                phase = EidPhase.ENTER_CAN
            }
        },
    )

    ContentScreen(
        toolBarConfig = ToolbarConfig(title = "e-dowód"),
        navigatableAction = ScreenNavigateAction.BACKABLE,
        onBack = { navController.popBackStack() },
        imePaddingConfig = ImePaddingConfig.ONLY_CONTENT,
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (phase) {
                EidPhase.ENTER_CAN -> {
                    Text(
                        "Wpisz numer CAN: 6 cyfr z przodu dowodu, w prawym dolnym rogu.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    OutlinedTextField(
                        value = can,
                        onValueChange = { v -> can = v.filter { it.isDigit() }.take(6); error = null },
                        label = { Text("CAN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let { Text(it, color = AidColors.Red, fontWeight = FontWeight.SemiBold) }
                    AidBigButton(
                        "Dalej: przyłóż dowód",
                        onClick = { error = null; phase = EidPhase.WAITING },
                        enabled = can.length == 6,
                    )
                }
                EidPhase.WAITING -> {
                    Text("Przyłóż dowód do tyłu telefonu", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Trzymaj nieruchomo kilka sekund, aż pojawi się wynik. Antena NFC jest zwykle na środku pleców telefonu.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    CircularProgressIndicator()
                    AidBigButton("Zmień CAN", onClick = { phase = EidPhase.ENTER_CAN }, primary = false)
                }
                EidPhase.READING -> {
                    Text("Czytam dowód… nie odsuwaj", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    CircularProgressIndicator()
                }
            }
        }
    }
}
