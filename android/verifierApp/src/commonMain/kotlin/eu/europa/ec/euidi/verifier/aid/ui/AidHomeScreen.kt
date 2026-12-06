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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import eu.europa.ec.euidi.verifier.aid.Point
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
    /** Punkty aktywowane kodem na tym telefonie (tylko one są w przełączniku profili). */
    val active: List<Point>,
    /** null = żaden punkt nie jest aktywny. */
    val selected: String?,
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
    var codeRejected by remember { mutableStateOf(false) } // 401 przy synchronizacji → przycisk „Wpisz kod”
    var redirectedToSetup by remember { mutableStateOf(false) } // tylko raz, bez pętli przy „wstecz”
    var showServerDialog by remember { mutableStateOf(false) }
    var serverDraft by remember { mutableStateOf("") }

    suspend fun refresh(select: String? = null) {
        val a = AidConfig.action()
        if (select != null) {
            store.setSelectedPoint(select)
            syncMessage = null
            codeRejected = false
        }
        val settings = store.settings()
        if (serverUrl == null) serverUrl = settings.serverUrl?.takeIf { it.isNotBlank() } ?: AidSync.DEFAULT_SERVER_URL
        val active = a.points.filter { it.id in settings.pointCodes }
        if (active.isEmpty()) {
            state = HomeState(a, active, null, emptyMap(), 0)
            if (!redirectedToSetup) {
                redirectedToSetup = true
                navController.navigate(NavItem.AidSetup)
            }
            return
        }
        val sel = settings.selectedPoint?.takeIf { id -> active.any { it.id == id } } ?: active.first().id
        // Pozostałe ekrany czytają wybrany profil z ustawień: zapisujemy, żeby nie wróciły do points.first().
        if (settings.selectedPoint != sel) store.setSelectedPoint(sel)
        state = HomeState(a, active, sel, store.syncState(sel).lastSync, store.pending(sel).size)
    }

    fun showResult(r: SyncResult, first: Boolean = false) {
        syncMessage = when (r) {
            is SyncResult.Ok -> (if (first) "Pierwsza synchronizacja: " else "Zsynchronizowano: ") +
                "wysłano ${r.sent}, odebrano ${r.received}" to false
            is SyncResult.Failed -> (if (first) "Pierwsza synchronizacja się nie udała: " else "") + r.message to true
            SyncResult.Unauthorized -> {
                codeRejected = true
                "${SyncResult.Unauthorized.MESSAGE}. Wpisz kod ponownie." to true
            }
        }
    }

    fun runSync(pointId: String) {
        scope.launch {
            syncing = true
            syncMessage = null
            codeRejected = false
            showResult(sync.sync(pointId))
            refresh()
            syncing = false
        }
    }

    // Jedyna automatyczna synchronizacja: pierwsza po aktywacji kodem (gdy aktywacja była bez sieci).
    // Próbujemy przy wejściu na ekran / zmianie profilu, aż serwer potwierdzi kod; potem tylko przycisk.
    suspend fun firstSyncIfNeeded() {
        val pointId = state?.selected ?: return
        if (syncing || codeRejected) return
        syncing = true
        sync.firstSyncIfNeeded(pointId)?.let {
            showResult(it, first = true)
            refresh()
        }
        syncing = false
    }

    // Odświeżanie po powrocie z wyniku / rekordów.
    LifecycleEffect(LocalLifecycleOwner.current, Lifecycle.Event.ON_RESUME) {
        PersonHolder.clear()
        scanError = null
        scope.launch {
            refresh()
            firstSyncIfNeeded()
        }
    }

    if (showServerDialog) {
        AlertDialog(
            onDismissRequest = { showServerDialog = false },
            title = { Text("Adres serwera") },
            text = {
                OutlinedTextField(
                    value = serverDraft,
                    onValueChange = { serverDraft = it },
                    label = { Text("Pusty = domyślny; laptop: http://IP:8000") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = serverDraft.trim().ifEmpty { AidSync.DEFAULT_SERVER_URL }
                    serverUrl = url
                    showServerDialog = false
                    scope.launch { store.setServerUrl(url) }
                }) { Text("Zapisz") }
            },
            dismissButton = { TextButton(onClick = { showServerDialog = false }) { Text("Anuluj") } },
        )
    }

    ContentScreen(toolBarConfig = ToolbarConfig(title = "Punkt wydawania")) { padding ->
        val s = state ?: return@ContentScreen
        val selected = s.selected
        if (selected == null) {
            // Żaden punkt nie jest aktywny: najpierw kod punktu.
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AidSectionTitle("Ten telefon nie ma aktywnego punktu")
                Text("Wpisz kod z karty punktu.", style = MaterialTheme.typography.bodyLarge)
                AidBigButton("Aktywuj punkt", onClick = { navController.navigate(NavItem.AidSetup) })
            }
            return@ContentScreen
        }
        val point = s.action.point(selected)!!
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Przełącznik profilu: tylko punkty aktywowane kodem; drugi punkt symulowany na tym
            // samym telefonie (osobne dane).
            Column {
                Text(
                    "Punkt: ${point.name} (${point.org})",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "Wydawanie zasobów",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                s.active.forEach { p ->
                    val label = "${'A' + s.action.points.indexOf(p)} · ${p.org}"
                    val onClick = { scope.launch { refresh(select = p.id); firstSyncIfNeeded() }; Unit }
                    if (p.id == selected) {
                        Button(onClick = onClick, modifier = Modifier.weight(1f)) { Text(label) }
                    } else {
                        OutlinedButton(onClick = onClick, modifier = Modifier.weight(1f)) { Text(label) }
                    }
                }
                if (s.active.size < s.action.points.size) {
                    OutlinedButton(onClick = { navController.navigate(NavItem.AidSetup) }) { Text("+ Punkt") }
                }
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
            AidBigButton(
                if (syncing) "Synchronizuję…" else "Synchronizuj ${point.org}",
                onClick = { runSync(selected) },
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
            if (codeRejected) {
                AidBigButton("Wpisz kod punktu", onClick = { navController.navigate(NavItem.AidSetup) }, primary = false)
            }
            Spacer(Modifier.height(8.dp))
            AidBigButton("Zapisane rekordy", onClick = { navController.navigate(NavItem.AidRecords) }, primary = false)
            // Adres serwera ukryty: domyślny albo zapisany przy aktywacji. Zmiana tylko awaryjnie (laptop: http://IP:8000).
            TextButton(onClick = { serverDraft = serverUrl.orEmpty(); showServerDialog = true }) { Text("Serwer") }
            AidPacketSection(onChanged = { scope.launch { refresh() } }) // LoRa/SMS: paczki RAZ1 (lora/WPIECIE.md)
        }
    }
}
