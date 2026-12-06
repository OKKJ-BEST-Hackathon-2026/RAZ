// LoRa/SMS: wymiana rekordów bez internetu. Paczka RAZ1 (AidPacket.kt) jako tekst: SMS, czat Meshtastic (LoRa),
// dowolny komunikator. Otwierane z ekranu startowego jako pełnoekranowe okno (bez nowej trasy w NavItem/NavHost).
// Wpięcie w AidHomeScreen: jedna linia, patrz lora/WPIECIE.md.
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.europa.ec.euidi.verifier.aid.Action
import eu.europa.ec.euidi.verifier.aid.AidConfig
import eu.europa.ec.euidi.verifier.aid.AidPacket
import eu.europa.ec.euidi.verifier.aid.AidPacketException
import eu.europa.ec.euidi.verifier.aid.AidPacketService
import eu.europa.ec.euidi.verifier.aid.AidSmsInbox
import eu.europa.ec.euidi.verifier.aid.AidSmsOutbox
import eu.europa.ec.euidi.verifier.aid.AidStore
import eu.europa.ec.euidi.verifier.aid.SmsImport
import eu.europa.ec.euidi.verifier.aid.SmsSendResult
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Sekcja na ekranie startowym: przycisk otwierający wymianę paczek.
 * [onChanged] wołane po wczytaniu nowych rekordów (ekran startowy odświeża liczniki).
 */
@Composable
internal fun AidPacketSection(onChanged: () -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    val auto = rememberSmsAutoReceive()
    var lastSms by remember { mutableStateOf<SmsImport?>(null) }
    val send = rememberSmsAutoSend()
    var lastSend by remember { mutableStateOf<SmsSendResult?>(null) }
    val scope = rememberCoroutineScope()
    // Wyniki wysyłki: z budzika co 30 minut (także gdy ekran był zamknięty) i z „Wyślij teraz”.
    LaunchedEffect(Unit) { AidSmsOutbox.events.collect { lastSend = it } }
    // SMS z paczką RAZ1 wczytany w tle (AidSmsReceiver): odśwież ekran startowy i pokaż wynik.
    LaunchedEffect(Unit) {
        AidSmsInbox.events.collect {
            lastSms = it
            if (it.newRecords > 0) onChanged()
        }
    }
    // Automatyczny odbiór SMS jest domyślnie włączony: przy pierwszym wejściu system pyta o uprawnienie.
    LaunchedEffect(Unit) { auto.enableByDefault() }
    AidBigButton("Bez internetu: SMS / LoRa", onClick = { open = true }, primary = false)
    if (auto.supported) {
        if (auto.enabled) {
            Text("Automatyczny odbiór SMS RAZ1: włączony ✓", color = AidColors.Green, fontWeight = FontWeight.SemiBold)
        } else {
            OutlinedButton(onClick = { auto.enable() }, modifier = Modifier.fillMaxWidth()) {
                Text("Włącz automatyczny odbiór SMS")
            }
        }
    }
    if (send.enabled) {
        Text(
            "Automatyczna wysyłka SMS do …${send.number.takeLast(3)}: co ${AidSmsOutbox.INTERVAL_MIN} min ✓", // numer skrócony: ekran bywa na rzutniku
            color = AidColors.Green,
            fontWeight = FontWeight.SemiBold,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                scope.launch { lastSend = send.sendPending() ?: SmsSendResult(0, 0, 0, null) }
            }, modifier = Modifier.weight(1f)) { Text("Wyślij teraz") }
            OutlinedButton(onClick = {
                send.disable()
                lastSend = null
            }, modifier = Modifier.weight(1f)) { Text("Wyłącz automat") }
        }
    } else if (send.supported && send.number.isNotBlank()) {
        // Automat był ustawiony i wyłączony: włączenie jednym przyciskiem (numer zapamiętany).
        OutlinedButton(onClick = { send.enable(send.number) }, modifier = Modifier.fillMaxWidth()) {
            Text("Włącz automatyczną wysyłkę SMS (co ${AidSmsOutbox.INTERVAL_MIN} min)")
        }
    }
    lastSend?.let {
        val text = if (it.messages == 0 && it.failed == 0) "Nic nie czeka na wysłanie" else it.message()
        Text(text, color = if (it.failed == 0) AidColors.Green else AidColors.Red, fontWeight = FontWeight.SemiBold)
    }
    lastSms?.let {
        val color = when {
            it.newRecords > 0 -> AidColors.Green
            it.rejected > 0 -> AidColors.Red
            else -> MaterialTheme.colorScheme.onBackground
        }
        Text(it.message(), color = color, fontWeight = FontWeight.SemiBold)
    }
    if (open) {
        Dialog(
            onDismissRequest = { open = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            PacketScreen(onClose = { open = false }, onChanged = onChanged, send = send)
        }
    }
}

private enum class Carrier(val label: String, val maxChars: Int) {
    SMS("SMS (160 znaków)", AidPacket.SMS_CHARS),
    LORA("LoRa, czat Meshtastic (200)", AidPacket.MESHTASTIC_CHARS),
}

@Composable
private fun PacketScreen(onClose: () -> Unit, onChanged: () -> Unit, send: SmsAutoSend) {
    val store = koinInject<AidStore>()
    val service = remember(store) { AidPacketService(store) }
    val tools = rememberPacketTools()
    val scope = rememberCoroutineScope()

    var action by remember { mutableStateOf<Action?>(null) }
    var pointId by remember { mutableStateOf<String?>(null) }
    var carrier by remember { mutableStateOf(Carrier.SMS) }
    var frames by remember { mutableStateOf<List<String>?>(null) }
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // tekst, czy błąd

    LaunchedEffect(Unit) {
        AidSmsInbox.events.collect { message = it.message() to (it.newRecords == 0 && it.rejected > 0) }
    }
    LaunchedEffect(Unit) {
        val a = AidConfig.action()
        action = a
        pointId = store.settings().selectedPoint?.takeIf { a.point(it) != null } ?: a.points.first().id
    }

    fun prepare() {
        val p = pointId ?: return
        scope.launch {
            message = null
            frames = try {
                service.export(p, carrier.maxChars)
            } catch (e: AidPacketException) {
                message = "Nie da się spakować: ${e.message}" to true
                null
            }
        }
    }

    fun load() {
        val p = pointId ?: return
        val a = action ?: return
        scope.launch {
            val r = service.import(p, input)
            message = when {
                r.packets == 0 -> "Nie znaleziono paczki (tekst zaczyna się od ${AidPacket.PREFIX})" to true
                r.errors.isNotEmpty() && r.newRecords == 0 -> "Odrzucono: ${r.errors.first()}" to true
                r.packets == r.ownSkipped -> "To paczka z tego samego punktu — nic do dopisania" to true
                else -> {
                    val orgs = r.fromPoints.joinToString { a.point(it)?.org ?: it }
                    val extra = if (r.errors.isNotEmpty()) " Odrzucono paczek: ${r.errors.size}." else ""
                    "Dopisano nowych rekordów: ${r.newRecords} (z $orgs).$extra" to false
                }
            }
            if (r.newRecords > 0) {
                input = ""
                onChanged()
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Bez internetu: SMS / LoRa",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClose) { Text("Zamknij") }
        }
        val a = action ?: return@Column
        val point = a.point(pointId ?: return@Column) ?: return@Column
        Text(
            "Paczka zawiera tylko odcisk (pseudonim), zasób, czas i punkt. Bez imion, nazwisk i dat urodzenia.",
            style = MaterialTheme.typography.bodyMedium,
        )

        // --- wysyłka ---
        AidSectionTitle("Wyślij rekordy punktu ${point.name} (${point.org})")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Carrier.entries.forEach { c ->
                val pick = { carrier = c; frames = null }
                if (c == carrier) {
                    androidx.compose.material3.Button(onClick = pick, modifier = Modifier.weight(1f)) { Text(c.label) }
                } else {
                    OutlinedButton(onClick = pick, modifier = Modifier.weight(1f)) { Text(c.label) }
                }
            }
        }
        AidBigButton("Przygotuj paczki", onClick = { prepare() })
        frames?.let { list ->
            if (list.isEmpty()) Text("Ten punkt nie ma jeszcze żadnych rekordów.")
            list.forEachIndexed { i, text ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Paczka ${i + 1}/${list.size} · ${text.length} znaków",
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (carrier == Carrier.SMS) {
                                OutlinedButton(onClick = {
                                    if (!tools.sms(text)) message = "Brak aplikacji SMS" to true
                                }) { Text("SMS") }
                            }
                            OutlinedButton(onClick = {
                                if (!tools.share(text)) message = "Nie da się udostępnić" to true
                            }) { Text("Udostępnij") }
                            OutlinedButton(onClick = {
                                tools.copy(text)
                                message = "Skopiowano paczkę ${i + 1}" to false
                            }) { Text("Kopiuj") }
                        }
                    }
                }
            }
        }

        // --- automatyczna wysyłka ---
        if (send.supported) {
            AidSectionTitle("Automatyczna wysyłka SMS")
            var number by remember { mutableStateOf(send.number) }
            OutlinedTextField(
                value = number,
                onValueChange = { number = it },
                label = { Text("Numer drugiego punktu (jeden telefon: własny numer)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
            )
            if (send.enabled) {
                Text(
                    "Włączona: co ${AidSmsOutbox.INTERVAL_MIN} minut nowe rekordy tego punktu idą SMS-em same " +
                        "(także przy zamkniętej aplikacji i po restarcie telefonu). Od razu: „Wyślij teraz” na ekranie startowym.",
                    color = AidColors.Green,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { send.enable(number) }, modifier = Modifier.weight(1f)) { Text("Zapisz numer") }
                    OutlinedButton(onClick = { send.disable() }, modifier = Modifier.weight(1f)) { Text("Wyłącz") }
                }
            } else {
                AidBigButton("Włącz automatyczną wysyłkę", onClick = { send.enable(number) }, enabled = number.any { it.isDigit() })
            }
            Text(
                "Każdy rekord idzie raz, po potwierdzeniu od sieci. Bez zasięgu czeka do następnej rundy. " +
                    "Ręczna wysyłka (SMS / LoRa powyżej) działa niezależnie od automatu. " +
                    "Odbiorca dopisuje tylko to, czego nie ma, więc powtórka niczego nie dubluje.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // --- odbiór ---
        AidSectionTitle("Wczytaj paczkę od innego punktu")
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("Wklej SMS / wiadomość z ${AidPacket.PREFIX}…") },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                tools.paste()?.let { input = if (input.isBlank()) it else input + "\n" + it }
                    ?: run { message = "Schowek jest pusty" to true }
            }, modifier = Modifier.weight(1f)) { Text("Wklej") }
            androidx.compose.material3.Button(
                onClick = { load() },
                enabled = input.isNotBlank(),
                modifier = Modifier.weight(1f),
            ) { Text("Wczytaj") }
        }
        Text(
            "Z włączonym automatycznym odbiorem SMS z paczką wczytuje się sam, bez wklejania. " +
                "Paczka dopisuje rekordy (CZERWONY działa od razu), ale nie odświeża „dane z punktu…”: " +
                "dla drogich zasobów ŻÓŁTY zostaje do synchronizacji z serwerem.",
            style = MaterialTheme.typography.bodySmall,
        )
        message?.let { (text, isError) ->
            Text(text, color = if (isError) AidColors.Red else AidColors.Green, fontWeight = FontWeight.SemiBold)
        }
    }
}
