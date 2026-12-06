// A7: synchronizacja profilu z serwerem (docs/KONTRAKTY.md §5): POST /api/v1/sync.
// Logika (kolejność, zapis odpowiedzi) jest oddzielona od HTTP, żeby dało się ją testować bez sieci.
package eu.europa.ec.euidi.verifier.aid

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
internal data class SyncRequest(
    @SerialName("point_id") val pointId: String,
    val cursor: Long,
    val records: List<AidRecord>,
)

@Serializable
internal data class SyncResponse(
    val accepted: List<String> = emptyList(),
    val records: List<AidRecord> = emptyList(),
    val cursor: Long,
    @SerialName("last_sync") val lastSync: Map<String, String> = emptyMap(),
)

/** Wynik do pokazania wolontariuszowi. */
internal sealed interface SyncResult {
    data class Ok(val sent: Int, val received: Int) : SyncResult
    data class Failed(val message: String) : SyncResult

    /** 401: kod nie pasuje do punktu. Przy zwykłej synchronizacji kod zostaje zapisany. */
    data object Unauthorized : SyncResult {
        const val MESSAGE = "Kod nie pasuje do punktu"
    }
}

/** Wynik aktywacji punktu kodem (docs/HTTPS_KODY_PUNKTOW.md §2). */
internal sealed interface ActivationResult {
    /** Serwer potwierdził kod; [received] nowych rekordów innych punktów. */
    data class Active(val received: Int) : ActivationResult

    /** Serwer odrzucił kod (401); kod usunięty z telefonu. */
    data object WrongCode : ActivationResult

    /** Kod ma zły format; nic nie zapisano. */
    data object Invalid : ActivationResult

    /** Brak sieci / błąd serwera: kod zapisany, sprawdzimy przy pierwszej synchronizacji. */
    data class Saved(val message: String) : ActivationResult
}

/** Błąd z czytelnym komunikatem po polsku. */
internal open class SyncException(message: String) : Exception(message)

/** Serwer odpowiedział 401 (zły kod albo kod innego punktu). */
internal class SyncUnauthorizedException : SyncException(SyncResult.Unauthorized.MESSAGE)

/** Wysyła żądanie z kodem punktu i zwraca odpowiedź serwera (albo rzuca [SyncException]). */
internal fun interface SyncTransport {
    suspend fun send(serverUrl: String, code: String, request: SyncRequest): SyncResponse
}

internal class AidSync(
    private val store: AidStore,
    private val transport: SyncTransport = KtorSyncTransport(),
    private val action: suspend () -> Action = { AidConfig.action() },
) {
    /**
     * Aktywacja = zwykła synchronizacja z kodem (bez nowego endpointu). Zły kod → usunięty;
     * brak sieci → kod zostaje (offline-first: punkt może wydawać od razu).
     */
    suspend fun activate(pointId: String, rawCode: String, serverUrl: String? = null): ActivationResult {
        val code = normalizeCode(rawCode)
        if (!isValidCode(code)) return ActivationResult.Invalid
        if (!serverUrl.isNullOrBlank()) store.setServerUrl(serverUrl)
        store.setPointCode(pointId, code)
        store.setSelectedPoint(pointId)
        return when (val r = sync(pointId)) {
            is SyncResult.Ok -> ActivationResult.Active(r.received)
            SyncResult.Unauthorized -> {
                store.removePointCode(pointId)
                ActivationResult.WrongCode
            }
            is SyncResult.Failed -> ActivationResult.Saved(r.message)
        }
    }

    /**
     * Jedyna automatyczna synchronizacja: pierwsza po aktywacji punktu kodem. Przy aktywacji z siecią robi ją
     * już [activate]; tu nadrabiamy aktywację bez sieci (kod zapisany, niepotwierdzony). Po pierwszym udanym
     * syncu punkt jest potwierdzony i dalej synchronizujemy tylko przyciskiem.
     * null = nic do zrobienia (brak kodu albo już potwierdzony).
     */
    suspend fun firstSyncIfNeeded(pointId: String): SyncResult? {
        val settings = store.settings()
        if (pointId !in settings.pointCodes || pointId in settings.verifiedPoints) return null
        // Telefony aktywowane przed tą zmianą: udany sync zostawił ślad w stanie profilu.
        val state = store.syncState(pointId)
        if (state.cursor > 0 || state.lastSync.isNotEmpty() || state.acked.isNotEmpty()) {
            store.markVerified(pointId)
            return null
        }
        return sync(pointId)
    }

    suspend fun sync(pointId: String): SyncResult = try {
        val a = action()
        val settings = store.settings()
        val url = settings.serverUrl?.takeIf { it.isNotBlank() } ?: DEFAULT_SERVER_URL
        val code = settings.pointCodes[pointId]?.takeIf { it.isNotBlank() }
            ?: throw SyncException("Brak kodu punktu. Aktywuj punkt.")
        // Zawsze wysyłamy WSZYSTKIE własne wpisy (nie tylko niepotwierdzone): po resecie bazy
        // albo zmianie serwera nowy serwer też je dostanie. Serwer przyjmuje identyczne powtórki
        // bez dubli (INSERT po id, kontrola treści), więc to bezpieczne.
        val pendingIds = store.pending(pointId).mapTo(HashSet()) { it.id }
        val own = order(store.records(pointId).filter { it.pointId == pointId }, a)
        val known = store.records(pointId).mapTo(HashSet()) { it.id }
        val request = SyncRequest(pointId, store.syncState(pointId).cursor, own)
        val response = transport.send(normalizeUrl(url), code, request)
        store.applySync(pointId, response.accepted, response.records, response.cursor, response.lastSync)
        store.markVerified(pointId)
        SyncResult.Ok(
            sent = response.accepted.count { it in pendingIds },          // nowe (wcześniej niewysłane)
            received = response.records.count { it.id !in known },        // nowe od innych punktów
        )
    } catch (e: SyncUnauthorizedException) {
        SyncResult.Unauthorized
    } catch (e: SyncException) {
        SyncResult.Failed(e.message ?: "Błąd synchronizacji")
    }

    companion object {
        /** Domyślny serwer (VPS za Caddy, HTTPS). */
        const val DEFAULT_SERVER_URL = "https://hack.stryszek.net"

        /** Alfabet kodów: bez 0/O i 1/I. */
        const val CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        /** „ldk4-7qmx 9pra” → „LDK47QMX9PRA” (tak samo jak serwer). */
        fun normalizeCode(raw: String): String =
            raw.filterNot { it.isWhitespace() || it == '-' }.uppercase()

        fun isValidCode(normalized: String): Boolean =
            normalized.length == 12 && normalized.all { it in CODE_ALPHABET }

        /** „LDK47QMX9PRA” → „LDK4-7QMX-9PRA”. */
        fun formatCode(normalized: String): String = normalized.chunked(4).joinToString("-")

        /** KONTRAKTY §5: najpierw VOID, potem zasoby drogie, potem reszta (stabilnie). */
        fun order(records: List<AidRecord>, action: Action): List<AidRecord> =
            records.sortedBy {
                when {
                    it.kind == RecordKind.VOID -> 0
                    action.resource(it.resource)?.expensive == true -> 1
                    else -> 2
                }
            }

        /** „raz.example/” → „https://raz.example”. Laptop w hotspocie: wpisz jawnie „http://IP:8000”. */
        fun normalizeUrl(raw: String): String {
            val s = raw.trim().trimEnd('/')
            return if (s.startsWith("http://") || s.startsWith("https://")) s else "https://$s"
        }
    }
}

/** HTTP przez Ktor (silnik z platformy: OkHttp na Androidzie). JSON ręcznie przez AidJson. */
internal class KtorSyncTransport(
    private val client: HttpClient = HttpClient {
        install(HttpTimeout) {
            connectTimeoutMillis = 5_000
            requestTimeoutMillis = 15_000
        }
        expectSuccess = false
    },
) : SyncTransport {

    override suspend fun send(serverUrl: String, code: String, request: SyncRequest): SyncResponse {
        val response = try {
            client.post("$serverUrl/api/v1/sync") {
                header(HttpHeaders.Authorization, "Bearer $code")
                contentType(ContentType.Application.Json)
                setBody(AidJson.encodeToString(request))
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw SyncException("Brak połączenia z serwerem. Sprawdź sieć i adres.")
        }
        val body = response.bodyAsText()
        return when (response.status.value) {
            200 -> runCatching { AidJson.decodeFromString<SyncResponse>(body) }
                .getOrElse { throw SyncException("Niezrozumiała odpowiedź serwera") }
            401 -> throw SyncUnauthorizedException() // tylko status, treść nie ma znaczenia
            else -> throw SyncException("Serwer: ${detail(body) ?: "błąd ${response.status.value}"}")
        }
    }

    /** FastAPI zwraca {"detail": "..."}. */
    private fun detail(body: String): String? = runCatching {
        AidJson.parseToJsonElement(body).jsonObject["detail"]?.jsonPrimitive?.content
    }.getOrNull()
}
