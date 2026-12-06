// A6: ekran startowy punktu (KONTRAKTY §2.1): profil A/B, świeżość danych, akcje.
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import eu.europa.ec.euidi.verifier.aid.Action
import eu.europa.ec.euidi.verifier.aid.AidConfig
import eu.europa.ec.euidi.verifier.aid.AidStore
import eu.europa.ec.euidi.verifier.aid.AidSync
import eu.europa.ec.euidi.verifier.aid.SyncResult
import eu.europa.ec.euidi.verifier.aid.PersonHolder
import eu.europa.ec.euidi.verifier.aid.newUuid
import eu.europa.ec.euidi.verifier.domain.config.ConfigProvider
import eu.europa.ec.euidi.verifier.domain.config.model.AttestationType
import eu.europa.ec.euidi.verifier.domain.config.model.DocumentMode
import eu.europa.ec.euidi.verifier.presentation.component.content.ContentScreen
import eu.europa.ec.euidi.verifier.presentation.component.content.ToolbarConfig
import eu.europa.ec.euidi.verifier.presentation.component.utils.LifecycleEffect
import eu.europa.ec.euidi.verifier.presentation.model.RequestedDocsHolder
import eu.europa.ec.euidi.verifier.presentation.model.RequestedDocumentUi
import eu.europa.ec.euidi.verifier.presentation.navigation.NavItem
import eu.europa.ec.euidi.verifier.presentation.navigation.saveToCurrentBackStack
import eu.europa.ec.euidi.verifier.presentation.utils.Constants
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal fun NavGraphBuilder.aidHomeScreen(navController: NavController) {
    composable<NavItem.AidHome> { AidHomeScreen(navController) }
}

private data class HomeState(
    val action: Action,
    val selected: String,
    val lastSync: Map<String, String>,
    val pending: Int,
)

@Composable
internal fun AidHomeScreen(navController: NavController) {
    val store = koinInject<AidStore>()
    val config = koinInject<ConfigProvider>()
    val scope = rememberCoroutineScope()
    val sync = koinInject<AidSync>()
    var state by remember { mutableStateOf<HomeState?>(null) }
    var serverUrl by remember { mutableStateOf<String?>(null) } // null = jeszcze nie wczytany
    var syncing by remember { mutableStateOf(false) }
    var syncMessage by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // tekst, czy błąd
    val bluetoothOn = rememberBluetoothCheck()
    var scanError by remember { mutableStateOf<String?>(null) }

    suspend fun refresh(select: String? = null) {
        val a = AidConfig.action()
        if (select != null) {
            store.setSelectedPoint(select)
            syncMessage = null
        }
        val settings = store.settings()
        if (serverUrl == null) serverUrl = settings.serverUrl.orEmpty()
        val sel = settings.selectedPoint?.takeIf { a.point(it) != null } ?: a.points.first().id
        state = HomeState(a, sel, store.syncState(sel).lastSync, store.pending(sel).size)
    }

    fun runSync(pointId: String) {
        scope.launch {
            syncing = true
            syncMessage = null
            store.setServerUrl(serverUrl.orEmpty())
            syncMessage = when (val r = sync.sync(pointId)) {
                is SyncResult.Ok -> "Zsynchronizowano: wysłano ${r.sent}, odebrano ${r.received}" to false
                is SyncResult.Failed -> r.message to true
            }
            refresh()
            syncing = false
        }
    }

    // Odświeżanie po powrocie z wyniku / rekordów.
    LifecycleEffect(LocalLifecycleOwner.current, Lifecycle.Event.ON_RESUME) {
        PersonHolder.clear()
        scanError = null
        scope.launch { refresh() }
    }

    ContentScreen(toolBarConfig = ToolbarConfig(title = "Punkt wydawania")) { padding ->
        val s = state ?: return@ContentScreen
        val point = s.action.point(s.selected)!!
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(s.action.actionName, style = MaterialTheme.typography.bodyMedium)

            // Przełącznik profilu: drugi punkt symulowany na tym samym telefonie (osobne dane).
            AidSectionTitle("Punkt: ${point.name} (${point.org})")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                s.action.points.forEachIndexed { i, p ->
                    val label = "${'A' + i} · ${p.org}"
                    val onClick = { scope.launch { refresh(select = p.id) }; Unit }
                    if (p.id == s.selected) {
                        Button(onClick = onClick, modifier = Modifier.weight(1f)) { Text(label) }
                    } else {
                        OutlinedButton(onClick = onClick, modifier = Modifier.weight(1f)) { Text(label) }
                    }
                }
            }

            // Świeżość danych innych punktów (podstawa koloru ŻÓŁTEGO).
            s.action.points.filter { it.id != s.selected }.forEach { other ->
                Text(
                    "Dane z punktu ${other.name}: ${AidTime.ago(s.lastSync[other.id])}",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            if (s.pending > 0) {
                Text("Do wysłania: ${s.pending}", fontWeight = FontWeight.SemiBold)
            }

            AidBigButton("Skanuj portfel", onClick = {
                // Bez Bluetooth połączenie z portfelem kończy się samym „Error”.
                if (bluetoothOn() == false) {
                    scanError = "Włącz Bluetooth na obu telefonach (tryb samolotowy go wyłącza)"
                    return@AidBigButton
                }
                scanError = null
                val pidClaims = config.supportedDocuments.documents[AttestationType.Pid].orEmpty()
                navController.saveToCurrentBackStack(
                    key = Constants.REQUESTED_DOCUMENTS,
                    value = RequestedDocsHolder(
                        listOf(RequestedDocumentUi(newUuid(), AttestationType.Pid, DocumentMode.FULL, pidClaims))
                    ),
                )
                navController.navigate(NavItem.QrScan)
            })
            scanError?.let { Text(it, color = AidColors.Red, fontWeight = FontWeight.SemiBold) }
            AidBigButton("Przyłóż e-dowód", onClick = { navController.navigate(NavItem.AidEid) })
            AidBigButton("Wpis ręczny", onClick = { navController.navigate(NavItem.AidManual) })

            // Synchronizacja wybranego profilu z serwerem (KONTRAKTY §5).
            AidSectionTitle("Synchronizacja")
            OutlinedTextField(
                value = serverUrl.orEmpty(),
                onValueChange = { serverUrl = it },
                label = { Text("Adres serwera, np. 192.168.43.10:8000") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            AidBigButton(
                if (syncing) "Synchronizuję…" else "Synchronizuj ${point.org}",
                onClick = { runSync(s.selected) },
                enabled = !syncing,
                primary = false,
            )
            syncMessage?.let { (text, isError) ->
                Text(
                    text,
                    color = if (isError) AidColors.Red else AidColors.Green,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(8.dp))
            AidBigButton("Zapisane rekordy", onClick = { navController.navigate(NavItem.AidRecords) }, primary = false)
            AidPacketSection(onChanged = { scope.launch { refresh() } }) // LoRa/SMS: paczki RAZ1 (lora/WPIECIE.md)
        }
    }
}
