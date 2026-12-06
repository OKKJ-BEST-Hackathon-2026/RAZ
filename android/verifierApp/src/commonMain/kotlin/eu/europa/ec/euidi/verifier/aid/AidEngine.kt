// A4: odcisk, decyzja w punkcie (docs/KONTRAKTY.md §6), zapis rekordów.
// Działa offline, tylko na danych lokalnych profilu (AidStore).
package eu.europa.ec.euidi.verifier.aid

import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Osoba z weryfikacji (portfel / e-dowód / wpis ręczny). TYLKO W PAMIĘCI:
 * nigdy nie zapisywać ani nie logować; po policzeniu odcisku wystarcza [fp].
 */
internal data class Person(
    val familyName: String,
    val givenName: String,
    val birthDate: String, // RRRR-MM-DD
    val source: IdSource,
) {
    /** Do potwierdzenia twarzą w twarz: „Anna N.” (nie zapisujemy). */
    val displayName: String
        get() = "${givenName.trim().substringBefore(' ')} ${familyName.trim().take(1)}.".trim()

    override fun toString() = "Person(source=$source)" // bez danych osobowych w logach
}

/** Decyzja dla jednego zasobu: kafel na ekranie wyniku. */
internal data class ResourceDecision(val resource: Resource, val decision: Decision)

@OptIn(ExperimentalTime::class)
internal object DecisionRules {

    /** Rekordy ISSUE/RESERVE dla (fp, zasób), które nie zostały anulowane przez VOID. */
    fun active(records: List<AidRecord>, fp: String, resource: String): List<AidRecord> {
        val voided = records.filter { it.kind == RecordKind.VOID }.mapNotNullTo(HashSet()) { it.ref }
        return records.filter {
            it.fp == fp && it.resource == resource &&
                (it.kind == RecordKind.ISSUE || it.kind == RecordKind.RESERVE) &&
                it.id !in voided
        }
    }

    /**
     * KONTRAKTY §6:
     *  liczba(aktywne) >= limit → CZERWONY (punkt, organizacja, godzina ostatniego)
     *  zasób drogi i dla innego punktu dane starsze niż max_age_h albo nigdy → ŻÓŁTY
     *  inaczej → ZIELONY
     */
    fun decide(
        action: Action,
        pointId: String,
        records: List<AidRecord>,
        lastSync: Map<String, String>,
        fp: String,
        resource: Resource,
        now: Instant,
    ): Decision {
        val active = active(records, fp, resource.code)
        if (active.size >= resource.limit) {
            val last = active.maxBy { parseOrNull(it.deviceTs) ?: Instant.DISTANT_PAST }
            val org = action.point(last.pointId)?.org ?: last.pointId
            return Decision.Red(last.pointId, org, last.deviceTs, last.kind)
        }
        if (resource.expensive) {
            val maxAge = (resource.maxAgeH ?: 0).hours
            for (other in action.points) {
                if (other.id == pointId) continue
                val seen = lastSync[other.id]?.let(::parseOrNull)
                if (seen == null || now - seen > maxAge) {
                    return Decision.Yellow(other.id, lastSync[other.id])
                }
            }
        }
        return Decision.Green
    }

    fun parseOrNull(iso: String): Instant? = runCatching { Instant.parse(iso) }.getOrNull()
}

@OptIn(ExperimentalTime::class)
internal class AidEngine(
    private val store: AidStore,
    private val action: suspend () -> Action = { AidConfig.action() },
    private val now: () -> Instant = { Clock.System.now() },
) {
    /** Odcisk osoby wg §4; dane osobowe nie opuszczają pamięci. */
    suspend fun fingerprint(person: Person): String =
        Fingerprint.fingerprint(action().hmacKey, person.familyName, person.givenName, person.birthDate)

    /** Decyzje dla wszystkich zasobów akcji, w kolejności z konfiguracji. */
    suspend fun evaluate(pointId: String, fp: String): List<ResourceDecision> {
        val a = action()
        val records = store.records(pointId)
        val lastSync = store.syncState(pointId).lastSync
        val t = now()
        return a.resources.map { r ->
            ResourceDecision(r, DecisionRules.decide(a, pointId, records, lastSync, fp, r, t))
        }
    }

    /** „Wydaj”: tylko przy ZIELONYM. Zwraca zapisany rekord. [idEnc] to szyfrogram OPS albo null. */
    suspend fun issue(
        pointId: String,
        fp: String,
        resourceCode: String,
        source: IdSource,
        idEnc: String? = null,
    ): AidRecord = record(pointId, fp, resourceCode, source, RecordKind.ISSUE, idEnc) { it is Decision.Green }

    /** „Rezerwuj”: przy ZIELONYM lub ŻÓŁTYM (KONTRAKTY §2, §6). */
    suspend fun reserve(
        pointId: String,
        fp: String,
        resourceCode: String,
        source: IdSource,
        idEnc: String? = null,
    ): AidRecord = record(pointId, fp, resourceCode, source, RecordKind.RESERVE, idEnc) { it !is Decision.Red }

    /** Czy własny rekord ISSUE/RESERVE profilu można jeszcze anulować. */
    fun canVoid(pointId: String, ref: AidRecord, records: List<AidRecord>): Boolean =
        ref.pointId == pointId &&
            (ref.kind == RecordKind.ISSUE || ref.kind == RecordKind.RESERVE) &&
            records.none { it.kind == RecordKind.VOID && it.ref == ref.id }

    /** „Anuluj”: rekord VOID wskazujący [ref] (rekordy są niezmienne). Tylko własne, nieanulowane. */
    suspend fun void(pointId: String, ref: AidRecord): AidRecord {
        check(canVoid(pointId, ref, store.records(pointId))) { "Tego rekordu nie można anulować" }
        val r = AidRecord(
            id = newUuid(), pointId = pointId, kind = RecordKind.VOID, ref = ref.id,
            fp = ref.fp, resource = ref.resource, source = ref.source, deviceTs = nowIso(),
        )
        store.append(pointId, r)
        return r
    }

    private suspend fun record(
        pointId: String,
        fp: String,
        resourceCode: String,
        source: IdSource,
        kind: RecordKind,
        idEnc: String?,
        allowed: (Decision) -> Boolean,
    ): AidRecord {
        val decision = evaluate(pointId, fp).first { it.resource.code == resourceCode }.decision
        check(allowed(decision)) { "$kind niedozwolone: $decision" }
        val r = AidRecord(
            id = newUuid(), pointId = pointId, kind = kind, fp = fp,
            resource = resourceCode, source = source, deviceTs = nowIso(), idEnc = idEnc,
        )
        store.append(pointId, r)
        return r
    }
}
