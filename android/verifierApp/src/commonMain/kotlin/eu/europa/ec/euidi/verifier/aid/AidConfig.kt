// A2: wczytanie konfiguracji akcji z zasobów aplikacji.
// Plik composeResources/files/aid/action.json to kopia shared/action.json (zmieniać oba naraz).
package eu.europa.ec.euidi.verifier.aid

import eudiverifier.verifierapp.generated.resources.Res
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.ExperimentalResourceApi

internal object AidConfig {

    private const val PATH = "files/aid/action.json"

    private val mutex = Mutex()
    private var cached: Action? = null

    /** Konfiguracja akcji; czytana z zasobów raz, potem z pamięci. */
    @OptIn(ExperimentalResourceApi::class)
    suspend fun action(): Action = mutex.withLock {
        cached ?: parse(Res.readBytes(PATH).decodeToString()).also { cached = it }
    }

    fun parse(json: String): Action = AidJson.decodeFromString<Action>(json)
}
