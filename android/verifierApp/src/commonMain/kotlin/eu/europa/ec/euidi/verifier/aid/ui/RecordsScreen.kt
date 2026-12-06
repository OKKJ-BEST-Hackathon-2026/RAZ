// A6: zapisane rekordy profilu (KONTRAKTY §2.6): odcisk, zasób, czas, punkt + świeżość punktów.
// Pokazuje dokładnie to, co jest zapisane: tylko pseudonim (do demo: „co zapisujemy”).
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import eu.europa.ec.euidi.verifier.aid.Action
import eu.europa.ec.euidi.verifier.aid.AidConfig
import eu.europa.ec.euidi.verifier.aid.AidEngine
import eu.europa.ec.euidi.verifier.aid.AidRecord
import eu.europa.ec.euidi.verifier.aid.AidStore
import eu.europa.ec.euidi.verifier.aid.RecordKind
import eu.europa.ec.euidi.verifier.aid.SyncState
import eu.europa.ec.euidi.verifier.presentation.component.content.ContentScreen
import eu.europa.ec.euidi.verifier.presentation.component.content.ScreenNavigateAction
import eu.europa.ec.euidi.verifier.presentation.component.content.ToolbarConfig
import eu.europa.ec.euidi.verifier.presentation.navigation.NavItem
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal fun NavGraphBuilder.aidRecordsScreen(navController: NavController) {
    composable<NavItem.AidRecords> { RecordsScreen(navController) }
}

private data class RecordsState(
    val action: Action,
    val pointId: String,
    val records: List<AidRecord>,
    val sync: SyncState,
)

@Composable
internal fun RecordsScreen(navController: NavController) {
    val store = koinInject<AidStore>()
    val engine = koinInject<AidEngine>()
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<RecordsState?>(null) }
    var toVoid by remember { mutableStateOf<AidRecord?>(null) } // rekord czekający na potwierdzenie
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        val a = AidConfig.action()
        val p = store.settings().selectedPoint?.takeIf { a.point(it) != null } ?: a.points.first().id
        state = RecordsState(a, p, store.records(p).asReversed(), store.syncState(p))
    }

    LaunchedEffect(Unit) { load() }

    // A9: potwierdzenie anulowania (rekord VOID; oryginał zostaje, przestaje się liczyć).
    toVoid?.let { r ->
        val s = state
        val resource = s?.action?.resource(r.resource)?.name ?: r.resource
        AlertDialog(
            onDismissRequest = { toVoid = null },
            title = { Text("Anulować wpis?") },
            text = {
                Text(
                    "$resource, ${AidTime.dayClock(r.deviceTs)}. Wpis zostanie oznaczony jako anulowany " +
                        "(nie znika). Po synchronizacji inne punkty też przestaną go liczyć."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    toVoid = null
                    scope.launch {
                        message = runCatching { engine.void(s!!.pointId, r) }
                            .fold({ "Anulowano: $resource" }, { "Nie anulowano: ${it.message}" })
                        load()
                    }
                }) { Text("Anuluj wpis", color = AidColors.Red) }
            },
            dismissButton = { TextButton(onClick = { toVoid = null }) { Text("Wróć") } },
        )
    }

    ContentScreen(
        toolBarConfig = ToolbarConfig(title = "Zapisane rekordy"),
        navigatableAction = ScreenNavigateAction.BACKABLE,
        onBack = { navController.popBackStack() },
    ) { padding ->
        val s = state ?: return@ContentScreen
        val acked = s.sync.acked
        val voidedIds = s.records.filter { it.kind == RecordKind.VOID }.mapNotNullTo(HashSet()) { it.ref }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                val point = s.action.point(s.pointId)!!
                AidSectionTitle("Punkt: ${point.name} (${point.org})")
                Text(
                    if (s.action.opsPublicKeyB64u.isNullOrBlank()) {
                        "Zapisujemy tylko pseudonim (odcisk), zasób, czas i punkt. Bez imion, nazwisk i dat urodzenia."
                    } else {
                        "Zapisujemy pseudonim (odcisk), zasób, czas i punkt. Przy wydaniu i rezerwacji także " +
                            "imię, nazwisko i datę urodzenia ZASZYFROWANE kluczem OPS: telefon ich nie odczyta, " +
                            "OPS odkrywa je tylko przy duplikacie. Jawnie nie zapisujemy danych osobowych."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item { AidSectionTitle("Świeżość danych") }
            items(s.action.points) { p ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(p.name)
                    Text(AidTime.ago(s.sync.lastSync[p.id]), fontWeight = FontWeight.SemiBold)
                }
            }
            item { AidSectionTitle("Rekordy (${s.records.size})") }
            message?.let { m -> item { Text(m, fontWeight = FontWeight.SemiBold) } }
            if (s.records.isEmpty()) {
                item { Text("Brak rekordów") }
            }
            items(s.records, key = { it.id }) { r ->
                val org = s.action.point(r.pointId)?.org ?: r.pointId
                val resource = s.action.resource(r.resource)?.name ?: r.resource
                val kind = when (r.kind) {
                    RecordKind.ISSUE -> "wydanie"
                    RecordKind.RESERVE -> "rezerwacja"
                    RecordKind.VOID -> "anulowanie"
                }
                val status = when {
                    r.pointId != s.pointId -> "z synchronizacji"
                    r.id in acked -> "wysłany"
                    else -> "do wysłania"
                }
                val voided = r.id in voidedIds
                Column(Modifier.fillMaxWidth()) {
                    Text(r.fp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                    Text("$resource · $kind · $org · ${AidTime.dayClock(r.deviceTs)}")
                    Text(
                        "${r.source} · $status" +
                            (if (r.idEnc != null) " · dane zaszyfrowane (OPS)" else "") +
                            (if (voided) " · ANULOWANY" else ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (voided) AidColors.Red else Color.Unspecified,
                    )
                    if (engine.canVoid(s.pointId, r, s.records)) {
                        OutlinedButton(onClick = { toVoid = r }) { Text("Anuluj") }
                    }
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}
