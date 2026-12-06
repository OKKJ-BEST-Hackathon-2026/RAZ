// A2: modele danych (docs/KONTRAKTY.md §3, §6). Pola JSON 1:1 z kontraktem (snake_case).
package eu.europa.ec.euidi.verifier.aid

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Wspólny JSON dla konfiguracji, plików rekordów i synchronizacji. */
internal val AidJson = Json {
    ignoreUnknownKeys = true // nowe pola od serwera/konfiguracji nie psują aplikacji
    encodeDefaults = true    // "ref": null trafia do JSON-a, jak w kontrakcie
}

/** Konfiguracja akcji: shared/action.json. */
@Serializable
internal data class Action(
    @SerialName("action_id") val actionId: String,
    @SerialName("action_name") val actionName: String = "",
    @SerialName("hmac_key_b64u") val hmacKeyB64u: String,
    // Nieużywany od kodów punktów (docs/HTTPS_KODY_PUNKTOW.md §2); opcjonalny, żeby plik bez „token” się wczytał.
    val token: String = "",
    val points: List<Point>,
    val resources: List<Resource>,
    @SerialName("ops_public_key_b64u") val opsPublicKeyB64u: String? = null,
) {
    val hmacKey: ByteArray get() = Fingerprint.b64uDecode(hmacKeyB64u)

    fun point(id: String): Point? = points.firstOrNull { it.id == id }
    fun resource(code: String): Resource? = resources.firstOrNull { it.code == code }
}

@Serializable
internal data class Point(
    val id: String,   // "P-A"
    val name: String, // "OPS Lądek"
    val org: String,  // "OPS"
)

@Serializable
internal data class Resource(
    val code: String, // "OSUSZACZ"
    val name: String, // "Osuszacz"
    val limit: Int,
    val expensive: Boolean = false,
    @SerialName("max_age_h") val maxAgeH: Int? = null, // tylko dla drogich
)

@Serializable
internal enum class RecordKind { ISSUE, RESERVE, VOID }

@Serializable
internal enum class IdSource { EUDI, EID_NFC, MANUAL }

/** Rekord: jedyne, co zapisuje punkt. Niezmienny; anulowanie = nowy rekord VOID z `ref`. */
@Serializable
internal data class AidRecord(
    val id: String,
    @SerialName("point_id") val pointId: String,
    val kind: RecordKind,
    val ref: String? = null, // id anulowanego rekordu (tylko VOID)
    val fp: String,
    val resource: String,
    val source: IdSource,
    @SerialName("device_ts") val deviceTs: String, // ISO-8601 UTC
    // OPS: szyfrogram tożsamości; null = brak klucza albo VOID. Pustego pola nie wysyłamy wcale:
    // serwer bez integracji OPS odrzuca nieznane pola (extra="forbid"), nawet "id_enc": null.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("id_enc") val idEnc: String? = null,
)

/** Wynik decyzji dla jednego zasobu (KONTRAKTY §6); kolor kafla na ekranie wyniku. */
internal sealed interface Decision {
    /** ZIELONY: można wydać. */
    data object Green : Decision

    /** CZERWONY: limit wyczerpany; ostatni aktywny wpis ([kind]: wydanie albo rezerwacja) w punkcie [pointId] o [deviceTs]. */
    data class Red(
        val pointId: String,
        val org: String,
        val deviceTs: String,
        val kind: RecordKind = RecordKind.ISSUE,
    ) : Decision

    /** ŻÓŁTY: zasób drogi, dane z punktu [pointId] nieświeże (lub nigdy) → wolno tylko rezerwować. */
    data class Yellow(val pointId: String, val lastSync: String?) : Decision
}
