// A3: lokalne dane punktu (docs/KONTRAKTY.md §3, §5). Osobne pliki na profil:
//   records-<punkt>.jsonl  rekordy (własne + otrzymane z synchronizacji), tylko dopisywane
//   state-<punkt>.json     cursor, last_sync, id rekordów potwierdzonych przez serwer
//   settings.json          wybrany profil, adres serwera, kody punktów
// Zapisujemy wyłącznie rekordy z odciskiem, nigdy danych osobowych.
package eu.europa.ec.euidi.verifier.aid

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.use

/** Stan synchronizacji jednego profilu. */
@Serializable
internal data class SyncState(
    val cursor: Long = 0,
    /** point_id → czas ostatniej synchronizacji tego punktu z serwerem (ISO-8601). */
    @SerialName("last_sync") val lastSync: Map<String, String> = emptyMap(),
    /** id własnych rekordów potwierdzonych przez serwer (`accepted`). */
    val acked: Set<String> = emptySet(),
)

@Serializable
internal data class AidSettings(
    @SerialName("selected_point") val selectedPoint: String? = null,
    @SerialName("server_url") val serverUrl: String? = null,
    /** point_id → kod punktu (znormalizowany, 12 znaków). Prywatny katalog aplikacji, nie Keystore. */
    @SerialName("point_codes") val pointCodes: Map<String, String> = emptyMap(),
    /** Punkty, których kod serwer już potwierdził (pierwsza synchronizacja po aktywacji się udała). */
    @SerialName("verified_points") val verifiedPoints: Set<String> = emptySet(),
)

internal class AidStore(
    private val fs: FileSystem,
    private val dir: Path,
) {
    private val mutex = Mutex()

    /** Pamięć podręczna: point_id → rekordy w kolejności zapisu. */
    private val recordsCache = mutableMapOf<String, MutableList<AidRecord>>()
    private val stateCache = mutableMapOf<String, SyncState>()
    private var settingsCache: AidSettings? = null

    // --- ustawienia ---

    suspend fun settings(): AidSettings = mutex.withLock { loadSettings() }

    suspend fun setSelectedPoint(pointId: String) = mutex.withLock {
        saveSettings(loadSettings().copy(selectedPoint = pointId))
    }

    suspend fun setServerUrl(url: String) = mutex.withLock {
        saveSettings(loadSettings().copy(serverUrl = url.trim()))
    }

    suspend fun setPointCode(pointId: String, code: String) = mutex.withLock {
        val s = loadSettings()
        // Nowy kod wymaga ponownego potwierdzenia przez serwer (pierwsza synchronizacja).
        saveSettings(s.copy(pointCodes = s.pointCodes + (pointId to code), verifiedPoints = s.verifiedPoints - pointId))
    }

    suspend fun markVerified(pointId: String) = mutex.withLock {
        val s = loadSettings()
        if (pointId !in s.verifiedPoints) saveSettings(s.copy(verifiedPoints = s.verifiedPoints + pointId))
    }

    suspend fun removePointCode(pointId: String) = mutex.withLock {
        val s = loadSettings()
        saveSettings(s.copy(pointCodes = s.pointCodes - pointId, verifiedPoints = s.verifiedPoints - pointId))
    }

    // --- rekordy ---

    /** Wszystkie rekordy znane profilowi [pointId] (własne i otrzymane). */
    suspend fun records(pointId: String): List<AidRecord> = mutex.withLock {
        loadRecords(pointId).toList()
    }

    /** Dopisuje nowy własny rekord profilu. Rekordy są niezmienne. */
    suspend fun append(pointId: String, record: AidRecord) = mutex.withLock {
        require(record.pointId == pointId) { "rekord innego punktu: ${record.pointId}" }
        val list = loadRecords(pointId)
        if (list.any { it.id == record.id }) return@withLock
        appendLines(recordsPath(pointId), listOf(record))
        list += record
    }

    /** Własne rekordy profilu jeszcze niepotwierdzone przez serwer. */
    suspend fun pending(pointId: String): List<AidRecord> = mutex.withLock {
        val acked = loadState(pointId).acked
        loadRecords(pointId).filter { it.pointId == pointId && it.id !in acked }
    }

    // --- synchronizacja ---

    suspend fun syncState(pointId: String): SyncState = mutex.withLock { loadState(pointId) }

    /**
     * Zapisuje wynik POST /api/v1/sync: dopisuje nowe rekordy innych punktów (bez dubli),
     * oznacza [accepted] jako wysłane, zapamiętuje [cursor] i [lastSync].
     */
    suspend fun applySync(
        pointId: String,
        accepted: List<String>,
        received: List<AidRecord>,
        cursor: Long,
        lastSync: Map<String, String>,
    ) = mutex.withLock {
        val list = loadRecords(pointId)
        val known = list.mapTo(HashSet()) { it.id }
        val fresh = received.filter { it.pointId != pointId && known.add(it.id) }
        if (fresh.isNotEmpty()) {
            appendLines(recordsPath(pointId), fresh)
            list += fresh
        }
        val old = loadState(pointId)
        val state = old.copy(
            cursor = maxOf(old.cursor, cursor),
            lastSync = old.lastSync + lastSync,
            acked = old.acked + accepted,
        )
        writeAtomic(statePath(pointId), AidJson.encodeToString(state))
        stateCache[pointId] = state
    }

    // --- pliki ---

    private fun recordsPath(pointId: String) = dir / "records-${safe(pointId)}.jsonl"
    private fun statePath(pointId: String) = dir / "state-${safe(pointId)}.json"
    private val settingsPath get() = dir / "settings.json"

    /** id punktu trafia do nazwy pliku: tylko bezpieczne znaki. */
    private fun safe(pointId: String): String {
        require(pointId.isNotEmpty() && pointId.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            "niepoprawny point_id"
        }
        return pointId
    }

    private fun loadRecords(pointId: String): MutableList<AidRecord> =
        recordsCache.getOrPut(pointId) {
            val path = recordsPath(pointId)
            if (!fs.exists(path)) return@getOrPut mutableListOf()
            fs.read(path) { readUtf8() }
                .lineSequence()
                .filter { it.isNotBlank() }
                // Uszkodzona linia (np. awaria w trakcie zapisu) jest pomijana, nie wywala aplikacji.
                .mapNotNull { runCatching { AidJson.decodeFromString<AidRecord>(it) }.getOrNull() }
                .toMutableList()
        }

    private fun loadState(pointId: String): SyncState =
        stateCache.getOrPut(pointId) { readJson(statePath(pointId)) ?: SyncState() }

    private fun loadSettings(): AidSettings =
        settingsCache ?: (readJson<AidSettings>(settingsPath) ?: AidSettings()).also { settingsCache = it }

    private fun saveSettings(s: AidSettings) {
        writeAtomic(settingsPath, AidJson.encodeToString(s))
        settingsCache = s
    }

    private inline fun <reified T> readJson(path: Path): T? {
        if (!fs.exists(path)) return null
        return runCatching { AidJson.decodeFromString<T>(fs.read(path) { readUtf8() }) }.getOrNull()
    }

    private fun appendLines(path: Path, records: List<AidRecord>) {
        fs.createDirectories(dir)
        val needsNewline = endsWithoutNewline(path)
        fs.appendingSink(path).buffer().use { sink ->
            // Urwana ostatnia linia (awaria w trakcie zapisu): nowy rekord zaczyna się od nowej linii.
            if (needsNewline) sink.writeUtf8("\n")
            for (r in records) sink.writeUtf8(AidJson.encodeToString(r)).writeUtf8("\n")
        }
    }

    private fun endsWithoutNewline(path: Path): Boolean {
        if (!fs.exists(path)) return false
        return fs.openReadOnly(path).use { h ->
            val size = h.size()
            if (size == 0L) return@use false
            val last = ByteArray(1)
            h.read(size - 1, last, 0, 1)
            last[0] != '\n'.code.toByte()
        }
    }

    /** Zapis przez plik tymczasowy + podmianę: awaria w trakcie nie psuje starego pliku. */
    private fun writeAtomic(path: Path, text: String) {
        fs.createDirectories(dir)
        val tmp = path.parent!! / "${path.name}.tmp"
        fs.write(tmp) { writeUtf8(text) }
        fs.atomicMove(tmp, path)
    }
}
