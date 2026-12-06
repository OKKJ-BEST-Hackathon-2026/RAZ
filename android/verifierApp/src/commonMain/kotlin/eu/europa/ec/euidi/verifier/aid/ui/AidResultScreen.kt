// A6: ekran wyniku (KONTRAKTY §2.5): źródło + „Jan K.”, kafel na każdy zasób, Wydaj / Rezerwuj.
// Osoba tylko z PersonHolder (pamięć); zapisujemy wyłącznie rekord z odciskiem.
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import eu.europa.ec.euidi.verifier.aid.Action
import eu.europa.ec.euidi.verifier.aid.AidConfig
import eu.europa.ec.euidi.verifier.aid.AidEngine
import eu.europa.ec.euidi.verifier.aid.AidStore
import eu.europa.ec.euidi.verifier.aid.Decision
import eu.europa.ec.euidi.verifier.aid.IdSource
import eu.europa.ec.euidi.verifier.aid.Person
import eu.europa.ec.euidi.verifier.aid.encryptIdentity
import eu.europa.ec.euidi.verifier.aid.PersonHolder
import eu.europa.ec.euidi.verifier.aid.RecordKind
import eu.europa.ec.euidi.verifier.aid.ResourceDecision
import eu.europa.ec.euidi.verifier.presentation.component.content.ContentScreen
import eu.europa.ec.euidi.verifier.presentation.component.content.ScreenNavigateAction
import eu.europa.ec.euidi.verifier.presentation.component.content.ToolbarConfig
import eu.europa.ec.euidi.verifier.presentation.navigation.NavItem
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.hours
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

internal fun NavGraphBuilder.aidResultScreen(navController: NavController) {
    composable<NavItem.AidResult> { AidResultScreen(navController) }
}

private data class ResultState(
    val action: Action,
    val pointId: String,
    val fp: String,
    val decisions: List<ResourceDecision>,
    val idEnc: String?,
)

@Composable
internal fun AidResultScreen(navController: NavController) {
    val engine = koinInject<AidEngine>()
    val store = koinInject<AidStore>()
    val scope = rememberCoroutineScope()

    // Osoba czytana raz przy wejściu; po wyjściu ekran startowy czyści PersonHolder.
    val person: Person? = remember { PersonHolder.person }
    val error: String? = remember { PersonHolder.error }
    var state by remember { mutableStateOf<ResultState?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        val p = person ?: return
        val a = AidConfig.action()
        val point = store.settings().selectedPoint?.takeIf { a.point(it) != null } ?: a.points.first().id
        val fp = state?.fp ?: engine.fingerprint(p)
        // Raz na wejście i po każdym zapisie: Person jest jeszcze w pamięci. Synchronizacja wysyła zapisany szyfrogram.
        val idEnc = a.opsPublicKeyB64u?.let { encryptIdentity(it, p.familyName, p.givenName, p.birthDate) }
        state = ResultState(a, point, fp, engine.evaluate(point, fp), idEnc)
    }

    LaunchedEffect(Unit) {
        runCatching { reload() }.onFailure { message = "Błąd: ${it.message}" }
    }

    fun goHome() {
        navController.popBackStack(NavItem.AidHome, inclusive = false)
    }

    ContentScreen(
        toolBarConfig = ToolbarConfig(title = "Wynik"),
        navigatableAction = ScreenNavigateAction.BACKABLE,
        onBack = ::goHome,
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (person == null) {
                Text(
                    error ?: "Brak danych osoby. Zeskanuj portfel ponownie albo użyj wpisu ręcznego.",
                    color = AidColors.Red, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                )
                AidBigButton("Wróć", onClick = ::goHome)
                return@Column
            }

            SourceHeader(person)
            val s = state
            if (s != null) {
                val point = s.action.point(s.pointId)!!
                Text("Punkt: ${point.name} (${point.org})", style = MaterialTheme.typography.bodyMedium)
                // Uczciwie (CLAUDE.md): z kluczem OPS zapisujemy też zaszyfrowaną tożsamość, nie „tylko pseudonim”.
                Text(
                    "Pseudonim: ${s.fp}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    if (s.action.opsPublicKeyB64u.isNullOrBlank()) {
                        "Do zapisu trafia tylko pseudonim."
                    } else {
                        "Przy wydaniu zapisujemy pseudonim i dane zaszyfrowane kluczem OPS. " +
                            "Telefon nie może ich odczytać; OPS odkrywa je tylko przy duplikacie, z wpisem do dziennika."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                s.decisions.forEach { rd ->
                    ResourceTile(
                        rd = rd,
                        action = s.action,
                        onIssue = {
                            scope.launch {
                                runCatching { engine.issue(s.pointId, s.fp, rd.resource.code, person.source, s.idEnc) }
                                    .onSuccess { message = "Zapisano: wydano ${rd.resource.name}" }
                                    .onFailure { message = "Nie zapisano: ${it.message}" }
                                reload()
                            }
                        },
                        onReserve = {
                            scope.launch {
                                runCatching { engine.reserve(s.pointId, s.fp, rd.resource.code, person.source, s.idEnc) }
                                    .onSuccess { message = "Zapisano: zarezerwowano ${rd.resource.name}" }
                                    .onFailure { message = "Nie zapisano: ${it.message}" }
                                reload()
                            }
                        },
                    )
                }
            }
            message?.let { Text(it, fontWeight = FontWeight.SemiBold) }
            AidBigButton("Następna osoba", onClick = ::goHome, primary = false)
        }
    }
}

@Composable
private fun SourceHeader(person: Person) {
    val (label, color) = when (person.source) {
        IdSource.EUDI -> "Portfel UE ✓ podpis zweryfikowany" to AidColors.Green
        IdSource.EID_NFC -> "e-dowód ✓" to AidColors.Green
        IdSource.MANUAL -> "Wpis ręczny ⚠ wymaga weryfikacji" to AidColors.Yellow
    }
    Text(label, color = color, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    Text(person.displayName, fontSize = 28.sp, fontWeight = FontWeight.Bold)
    Text("Imię i inicjał tylko do potwierdzenia twarzą w twarz (jawnie ich nie zapisujemy)", style = MaterialTheme.typography.bodySmall)
}

@OptIn(ExperimentalTime::class)
@Composable
private fun ResourceTile(
    rd: ResourceDecision,
    action: Action,
    onIssue: () -> Unit,
    onReserve: () -> Unit,
) {
    val (color, text) = when (val d = rd.decision) {
        Decision.Green -> AidColors.Green to "Można wydać"
        is Decision.Red -> {
            val name = action.point(d.pointId)?.name ?: d.pointId
            val recent = runCatching { AidTime.now() - Instant.parse(d.deviceTs) < 12.hours }.getOrDefault(true)
            val time = if (recent) AidTime.clock(d.deviceTs) else AidTime.dayClock(d.deviceTs)
            val verb = if (d.kind == RecordKind.RESERVE) "Zarezerwowano" else "Wydano"
            AidColors.Red to "$verb w punkcie $name (${d.org}) o $time"
        }
        is Decision.Yellow -> {
            val name = action.point(d.pointId)?.name ?: d.pointId
            val age = if (d.lastSync == null) "brak danych" else "dane sprzed ${AidTime.ago(d.lastSync).removeSuffix(" temu")}"
            AidColors.Yellow to "Punkt $name: $age. Można tylko zarezerwować"
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(color).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(rd.resource.name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(text, color = Color.White, fontSize = 18.sp)
        val buttonColors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = color)
        when (rd.decision) {
            Decision.Green -> Button(onClick = onIssue, colors = buttonColors, modifier = Modifier.fillMaxWidth()) {
                Text("Wydaj", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            is Decision.Yellow -> Button(onClick = onReserve, colors = buttonColors, modifier = Modifier.fillMaxWidth()) {
                Text("Rezerwuj", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            is Decision.Red -> Unit
        }
    }
}
