// A6: wpis ręczny (KONTRAKTY §2.4): nazwisko, imię, data urodzenia → wynik „wymaga weryfikacji”.
// Pola istnieją tylko w pamięci ekranu; nic nie jest zapisywane poza rekordem z odciskiem.
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import eu.europa.ec.euidi.verifier.aid.BirthDate
import eu.europa.ec.euidi.verifier.aid.IdSource
import eu.europa.ec.euidi.verifier.aid.Person
import eu.europa.ec.euidi.verifier.aid.PersonHolder
import eu.europa.ec.euidi.verifier.presentation.component.content.ContentScreen
import eu.europa.ec.euidi.verifier.presentation.component.content.ImePaddingConfig
import eu.europa.ec.euidi.verifier.presentation.component.content.ScreenNavigateAction
import eu.europa.ec.euidi.verifier.presentation.component.content.ToolbarConfig
import eu.europa.ec.euidi.verifier.presentation.navigation.NavItem

internal fun NavGraphBuilder.aidManualScreen(navController: NavController) {
    composable<NavItem.AidManual> { ManualEntryScreen(navController) }
}

@Composable
internal fun ManualEntryScreen(navController: NavController) {
    // Bez rememberSaveable: dane osobowe nie trafiają do zapisanego stanu aplikacji.
    var family by remember { mutableStateOf("") }
    var given by remember { mutableStateOf("") }
    var birth by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (family.isBlank() || given.isBlank() || birth.isBlank()) {
            error = "Uzupełnij wszystkie pola"
            return
        }
        val date = runCatching { BirthDate.normalize(birth) }.getOrElse {
            error = "Data urodzenia: RRRR-MM-DD albo DD.MM.RRRR"
            return
        }
        PersonHolder.set(Person(family.trim(), given.trim(), date, IdSource.MANUAL))
        navController.navigate(NavItem.AidResult) { popUpTo(NavItem.AidHome) }
    }

    // Bez autokorekty (nie „poprawia” nazwisk); zwykła klawiatura, by działały polskie znaki.
    val nameKeyboard = KeyboardOptions(
        capitalization = KeyboardCapitalization.Words,
        autoCorrectEnabled = false,
        keyboardType = KeyboardType.Text,
        imeAction = ImeAction.Next,
    )

    ContentScreen(
        toolBarConfig = ToolbarConfig(title = "Wpis ręczny"),
        navigatableAction = ScreenNavigateAction.BACKABLE,
        onBack = { navController.popBackStack() },
        imePaddingConfig = ImePaddingConfig.ONLY_CONTENT,
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Dane z dokumentu okazanego przez osobę. Wynik będzie oznaczony „wymaga weryfikacji”.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = family, onValueChange = { family = it; error = null },
                label = { Text("Nazwisko") }, singleLine = true,
                keyboardOptions = nameKeyboard, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = given, onValueChange = { given = it; error = null },
                label = { Text("Imię") }, singleLine = true,
                keyboardOptions = nameKeyboard, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = birth, onValueChange = { birth = it; error = null },
                label = { Text("Data urodzenia (DD.MM.RRRR)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Phone, // cyfry + kropka/myślnik
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let { Text(it, color = AidColors.Red, fontWeight = FontWeight.SemiBold) }
            AidBigButton("Sprawdź", onClick = ::submit)
        }
    }
}
