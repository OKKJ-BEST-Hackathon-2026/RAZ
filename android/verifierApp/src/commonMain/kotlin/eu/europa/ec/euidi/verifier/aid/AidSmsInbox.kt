// LoRa/SMS: automatyczny odbiór paczek RAZ1 z SMS-ów. Część wspólna: wczytanie do profili i zdarzenia dla UI.
// Odbiornik systemowy: androidMain/aid/AidSmsReceiver.kt. Opis: lora/WPIECIE.md.
package eu.europa.ec.euidi.verifier.aid

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Wynik wczytania jednego SMS-a z paczką RAZ1 (bez treści i bez danych osobowych). */
internal data class SmsImport(
    val newRecords: Int,
    val fromOrgs: List<String>,
    val rejected: Int,
) {
    fun message(): String = when {
        newRecords > 0 -> "SMS RAZ1: dopisano ${recordsPl(newRecords)} z ${fromOrgs.joinToString()}"
        rejected > 0 -> "SMS RAZ1 odrzucony: zły podpis albo inna akcja"
        else -> "SMS RAZ1: nic nowego (już mamy te rekordy)"
    }
}

/** „1 rekord”, „3 rekordy”, „5 rekordów”. */
internal fun recordsPl(n: Int): String {
    val word = when {
        n == 1 -> "rekord"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "rekordy"
        else -> "rekordów"
    }
    return "$n $word"
}

internal object AidSmsInbox {

    private val _events = MutableSharedFlow<SmsImport>(extraBufferCapacity = 16)

    /** Każdy SMS z paczką RAZ1 wczytany w tle; ekran startowy odświeża wtedy liczniki. */
    val events: SharedFlow<SmsImport> = _events

    /**
     * Wczytuje paczki z treści SMS-a do każdego profilu punktu na tym telefonie oprócz nadawcy.
     * Na jednym telefonie z profilami A/B SMS z A trafia do B; na telefonie jednego punktu do tego punktu.
     * Zwraca null, gdy w treści nie ma paczki RAZ1 (zwykły SMS: nic nie robimy).
     * Każda paczka przechodzi te same kontrole co „Wczytaj” (znacznik akcji, podpis MAC).
     */
    suspend fun receive(store: AidStore, text: String, action: Action? = null): SmsImport? {
        if (AidPacket.extract(text).isEmpty()) return null
        val a = action ?: AidConfig.action()
        val service = AidPacketService(store) { a }
        var fresh = 0
        var rejected = 0
        val from = linkedSetOf<String>()
        for (point in a.points) {
            val r = service.import(point.id, text)
            fresh = maxOf(fresh, r.newRecords) // ten sam rekord w kilku profilach liczymy raz
            rejected = maxOf(rejected, r.errors.size)
            from += r.fromPoints
        }
        val result = SmsImport(fresh, from.map { id -> a.point(id)?.org ?: id }, rejected)
        _events.tryEmit(result)
        return result
    }
}
