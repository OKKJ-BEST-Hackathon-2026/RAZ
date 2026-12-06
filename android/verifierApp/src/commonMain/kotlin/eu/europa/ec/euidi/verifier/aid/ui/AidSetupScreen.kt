// Ekran „Wybierz swój punkt” (docs/HTTPS_KODY_PUNKTOW.md §2, §4 A3): kod punktu → aktywacja zwykłym syncem.
// Kod pasuje tylko do jednego punktu; na demo aktywujemy oba profile na jednym telefonie.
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import eu.europa.ec.euidi.verifier.aid.ActivationResult
import eu.europa.ec.euidi.verifier.aid.AidConfig
import eu.europa.ec.euidi.verifier.aid.AidStore
import eu.europa.ec.euidi.verifier.aid.AidSync
import eu.europa.ec.euidi.verifier.aid.Point
import eu.europa.ec.euidi.verifier.presentation.component.content.ContentScreen
import eu.europa.ec.euidi.verifier.presentation.component.content.ImePaddingConfig
import eu.europa.ec.euidi.verifier.presentation.component.content.ScreenNavigateAction
import eu.europa.ec.euidi.verifier.presentation.component.content.ToolbarConfig
import eu.europa.ec.euidi.verifier.presentation.navigation.NavItem
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal fun NavGraphBuilder.aidSetupScreen(navController: NavController) {
    composable<NavItem.AidSetup> { AidSetupScreen(navController) }
}

@Composable
internal fun AidSetupScreen(navController: NavController) {
    val store = koinInject<AidStore>()
    val sync = koinInject<AidSync>()
    val scope = rememberCoroutineScope()

    var points by remember { mutableStateOf<List<Point>>(emptyList()) }
    var active by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var serverUrl by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Pair<String, Color>?>(null) }
    var savedOffline by remember { mutableStateOf(false) } // żółty wynik: pokaż „Przejdź do punktu”

    suspend fun load() {
        points = AidConfig.action().points
        val s = store.settings()
        active = s.pointCodes.keys
        serverUrl = s.serverUrl?.takeIf { it.isNotBlank() } ?: AidSync.DEFAULT_SERVER_URL
    }
    LaunchedEffect(Unit) { load() }

    fun activate(p: Point) {
        scope.launch {
            busy = true
            message = null
            savedOffline = false
            when (val r = sync.activate(p.id, code, serverUrl)) {
                is ActivationResult.Active -> {
                    busy = false
                    navController.popBackStack() // ekran startowy odświeża się przy powrocie
                    return@launch
                }
                ActivationResult.WrongCode ->
                    message = "Kod nie pasuje do punktu ${p.name}" to AidColors.Red
                ActivationResult.Invalid ->
                    message = "Kod ma 12 znaków: litery i cyfry (bez 0, 1, I, O)" to AidColors.Red
                is ActivationResult.Saved -> {
                    message = "Brak połączenia: kod zapisany, sprawdzimy przy pierwszej synchronizacji. (${r.message})" to AidColors.Yellow
                    savedOffline = true
                }
            }
            load()
            busy = false
        }
    }

    ContentScreen(
        toolBarConfig = ToolbarConfig(title = "Wybierz swój punkt"),
        navigatableAction = if (active.isNotEmpty()) ScreenNavigateAction.BACKABLE else ScreenNavigateAction.NONE,
        onBack = { navController.popBackStack() },
        imePaddingConfig = ImePaddingConfig.ONLY_CONTENT,
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Wpisz kod z karty punktu. Kod pasuje tylko do jednego punktu.",
                style = MaterialTheme.typography.bodyMedium,
            )
            points.forEach { p ->
                val isActive = p.id in active
                AidBigButton(
                    text = "${p.name} (${p.org})" + if (isActive) " ✓" else "",
                    onClick = {
                        expanded = if (expanded == p.id) null else p.id
                        code = ""
                        message = null
                        savedOffline = false
                    },
                    primary = expanded == p.id,
                )
                if (expanded == p.id) {
                    if (isActive) Text("Punkt aktywny. Nowy kod zastąpi zapisany.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.uppercase(); message = null },
                        label = { Text("Kod punktu (XXXX-XXXX-XXXX)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AidBigButton(
                        if (busy) "Sprawdzam…" else "Aktywuj",
                        onClick = { activate(p) },
                        enabled = !busy && code.isNotBlank(),
                    )
                    message?.let { (text, color) -> Text(text, color = color, fontWeight = FontWeight.SemiBold) }
                    if (savedOffline) {
                        AidBigButton("Przejdź do punktu", onClick = { navController.popBackStack() }, primary = false)
                    }
                }
            }

            TextButton(onClick = { showAdvanced = !showAdvanced }) {
                Text(if (showAdvanced) "Ukryj zaawansowane" else "Zaawansowane")
            }
            if (showAdvanced) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("Adres serwera") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Laptop w hotspocie bez HTTPS: wpisz pełny adres, np. http://192.168.43.10:8000",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
