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
}

/** Błąd z czytelnym komunikatem po polsku. */
internal class SyncException(message: String) : Exception(message)

/** Wysyła żądanie i zwraca odpowiedź serwera (albo rzuca [SyncException]). */
internal fun interface SyncTransport {
    suspend fun send(serverUrl: String, token: String, request: SyncRequest): SyncResponse
}

internal class AidSync(
    private val store: AidStore,
    private val transport: SyncTransport = KtorSyncTransport(),
    private val action: suspend () -> Action = { AidConfig.action() },
) {
    suspend fun sync(pointId: String): SyncResult = try {
        val a = action()
        val url = store.settings().serverUrl?.takeIf { it.isNotBlank() }
            ?: throw SyncException("Wpisz adres serwera")
        // Zawsze wysyłamy WSZYSTKIE własne wpisy (nie tylko niepotwierdzone): po resecie bazy
        // albo zmianie serwera nowy serwer też je dostanie. Serwer przyjmuje identyczne powtórki
        // bez dubli (INSERT po id, kontrola treści), więc to bezpieczne.
        val pendingIds = store.pending(pointId).mapTo(HashSet()) { it.id }
        val own = order(store.records(pointId).filter { it.pointId == pointId }, a)
        val known = store.records(pointId).mapTo(HashSet()) { it.id }
        val request = SyncRequest(pointId, store.syncState(pointId).cursor, own)
        val response = transport.send(normalizeUrl(url), a.token, request)
        store.applySync(pointId, response.accepted, response.records, response.cursor, response.lastSync)
        SyncResult.Ok(
            sent = response.accepted.count { it in pendingIds },          // nowe (wcześniej niewysłane)
            received = response.records.count { it.id !in known },        // nowe od innych punktów
        )
    } catch (e: SyncException) {
        SyncResult.Failed(e.message ?: "Błąd synchronizacji")
    }

    companion object {
        /** KONTRAKTY §5: najpierw VOID, potem zasoby drogie, potem reszta (stabilnie). */
        fun order(records: List<AidRecord>, action: Action): List<AidRecord> =
            records.sortedBy {
                when {
                    it.kind == RecordKind.VOID -> 0
                    action.resource(it.resource)?.expensive == true -> 1
                    else -> 2
                }
            }

        /** „192.168.43.10:8000/” → „http://192.168.43.10:8000”. */
        fun normalizeUrl(raw: String): String {
            val s = raw.trim().trimEnd('/')
            return if (s.startsWith("http://") || s.startsWith("https://")) s else "http://$s"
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

    override suspend fun send(serverUrl: String, token: String, request: SyncRequest): SyncResponse {
        val response = try {
            client.post("$serverUrl/api/v1/sync") {
                header(HttpHeaders.Authorization, "Bearer $token")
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
            401 -> throw SyncException("Serwer odrzucił token")
            else -> throw SyncException("Serwer: ${detail(body) ?: "błąd ${response.status.value}"}")
        }
    }

    /** FastAPI zwraca {"detail": "..."}. */
    private fun detail(body: String): String? = runCatching {
        AidJson.parseToJsonElement(body).jsonObject["detail"]?.jsonPrimitive?.content
    }.getOrNull()
}
