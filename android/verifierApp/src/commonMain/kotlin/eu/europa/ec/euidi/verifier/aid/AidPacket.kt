// LoRa/SMS: kompaktowy format paczki RAZ1 (port lora/compact.py; wspólne wektory: lora/raz1_vectors.json).
// Rozszerzenie poza KONTRAKTAMI: te same rekordy (§3) w ~34 B zamiast ~190 B JSON, bez strat.
// Nowy plik: nie zmienia kodu A (AidStore/AidSync/AidModels), używa tylko ich publicznych funkcji.
//
// Paczka binarna:
//   nagłówek  wersja(1) | tag akcji(2) | nr punktu(1) | czas utworzenia(4, s od 1970) | flagi(1)
//   rekord    rodzaj<<6 | źródło<<4 | nr zasobu (1) | id(16) | fp(16) | wiek(varint zigzag, s) | [ref(16) tylko VOID]
//   MAC       HMAC-SHA256(K_pkt, nagłówek + rekordy)[0:4],  K_pkt = HMAC(klucz akcji, "raz-pkt-v1")
// Tekst (SMS, czat LoRa): "RAZ1." + base64url bez "=" (alfabet GSM-7, więc 160 znaków na SMS).
// Pole id_enc (OPS_INTEGRACJA) celowo NIE jedzie paczką: ~256 B nie mieści się w ramce LoRa;
// dojeżdża później przez HTTP (telefon i tak wysyła wszystkie własne rekordy przy synchronizacji).
package eu.europa.ec.euidi.verifier.aid

/** Rozpakowana paczka. */
internal data class RazPacket(
    val pointId: String,
    val created: String,
    val complete: Boolean,
    val records: List<AidRecord>,
)

internal class AidPacketException(message: String) : Exception(message)

internal object AidPacket {
    const val PREFIX = "RAZ1."
    const val SMS_CHARS = 160         // jeden SMS GSM-7
    const val MESHTASTIC_CHARS = 200  // jedna wiadomość w czacie Meshtastic (LoRa)

    private const val VERSION = 1
    private const val FLAG_COMPLETE = 0x01
    private const val MAC_LEN = 4
    private const val HEADER_LEN = 9
    private val KINDS = listOf(RecordKind.ISSUE, RecordKind.RESERVE, RecordKind.VOID)
    private val SOURCES = listOf(IdSource.EUDI, IdSource.EID_NFC, IdSource.MANUAL)
    private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val TS_RE = Regex("^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})Z$")
    private val TEXT_RE = Regex("RAZ1\\.[A-Za-z0-9_-]+")

    private fun tag(a: Action) =
        hmacSha256("raz-tag-v1".encodeToByteArray(), a.actionId.encodeToByteArray()).copyOf(2)

    private fun mac(a: Action, body: ByteArray): ByteArray {
        val key = hmacSha256(a.hmacKey, "raz-pkt-v1".encodeToByteArray())
        return hmacSha256(key, body).copyOf(MAC_LEN)
    }

    // --- kodowanie ---

    fun encode(
        action: Action,
        pointId: String,
        records: List<AidRecord>,
        created: String? = null,
        complete: Boolean = false,
    ): ByteArray {
        val t = createdEpoch(records, created)
        val body = Bytes()
        body.header(action, pointId, t, complete)
        for (r in records) body.add(record(action, r, pointId, t))
        val b = body.toByteArray()
        return b + mac(action, b)
    }

    fun decode(action: Action, data: ByteArray): RazPacket {
        if (data.size < HEADER_LEN + MAC_LEN) throw AidPacketException("paczka za krótka")
        val body = data.copyOfRange(0, data.size - MAC_LEN)
        val mac = data.copyOfRange(data.size - MAC_LEN, data.size)
        if (body[0].u() != VERSION) throw AidPacketException("nieznana wersja paczki")
        if (!body.copyOfRange(1, 3).contentEquals(tag(action))) throw AidPacketException("paczka z innej akcji")
        if (!constantTimeEquals(mac, mac(action, body))) {
            throw AidPacketException("zły podpis: paczka uszkodzona albo podrobiona")
        }
        val point = action.points.getOrNull(body[3].u()) ?: throw AidPacketException("nieznany punkt")
        val created = (body[4].u().toLong() shl 24) or (body[5].u().toLong() shl 16) or
            (body[6].u().toLong() shl 8) or body[7].u().toLong()
        val flags = body[8].u()

        val records = mutableListOf<AidRecord>()
        var i = HEADER_LEN
        while (i < body.size) {
            val head = body[i].u()
            val kind = KINDS.getOrNull(head shr 6) ?: throw AidPacketException("uszkodzony rekord")
            val source = SOURCES.getOrNull((head shr 4) and 3) ?: throw AidPacketException("uszkodzony rekord")
            val resource = action.resources.getOrNull(head and 15) ?: throw AidPacketException("uszkodzony rekord")
            if (i + 33 > body.size) throw AidPacketException("urwany rekord")
            val id = uuidString(body.copyOfRange(i + 1, i + 17))
            val fp = Fingerprint.b64uEncode(body.copyOfRange(i + 17, i + 33))
            val (age, next) = readVarint(body, i + 33)
            i = next
            var ref: String? = null
            if (kind == RecordKind.VOID) {
                if (i + 16 > body.size) throw AidPacketException("urwany rekord VOID")
                ref = uuidString(body.copyOfRange(i, i + 16))
                i += 16
            }
            records += AidRecord(
                id = id, pointId = point.id, kind = kind, ref = ref, fp = fp,
                resource = resource.code, source = source, deviceTs = epochToIso(created - unzigzag(age)),
            )
        }
        return RazPacket(point.id, epochToIso(created), flags and FLAG_COMPLETE != 0, records)
    }

    // --- tekst ---

    fun toText(data: ByteArray): String = PREFIX + Fingerprint.b64uEncode(data)

    fun fromText(action: Action, text: String): RazPacket {
        val t = text.trim()
        if (!t.startsWith(PREFIX)) throw AidPacketException("tekst paczki zaczyna się od $PREFIX")
        val data = runCatching { Fingerprint.b64uDecode(t.removePrefix(PREFIX)) }
            .getOrElse { throw AidPacketException("uszkodzony tekst paczki") }
        return decode(action, data)
    }

    /** Wszystkie paczki z wklejonego tekstu (kilka SMS-ów, dopiski komunikatora dookoła). */
    fun extract(text: String): List<String> = TEXT_RE.findAll(text).map { it.value }.distinct().toList()

    // --- dzielenie na wiadomości ---

    /**
     * Dzieli rekordy na paczki tekstowe po najwyżej [maxChars] znaków (SMS: 160, czat LoRa: 200).
     * Kolejność jak w KONTRAKTY §5: VOID, potem zasoby drogie, potem reszta.
     */
    fun textFrames(action: Action, pointId: String, records: List<AidRecord>, maxChars: Int, created: String? = null): List<String> {
        val t = createdEpoch(records, created)
        val ordered = records.sortedWith(
            compareBy<AidRecord>({ it.kind != RecordKind.VOID }, { action.resource(it.resource)?.expensive != true })
        )
        fun fits(bytes: Int) = PREFIX.length + (bytes * 4 + 2) / 3 <= maxChars
        val fixed = HEADER_LEN + MAC_LEN
        val out = mutableListOf<String>()
        var current = mutableListOf<AidRecord>()
        var size = fixed
        for (r in ordered) {
            val n = record(action, r, pointId, t).size
            if (!fits(fixed + n)) throw AidPacketException("rekord nie mieści się w wiadomości")
            if (!fits(size + n)) {
                out += toText(encode(action, pointId, current, epochToIso(t)))
                current = mutableListOf()
                size = fixed
            }
            current += r
            size += n
        }
        if (current.isNotEmpty()) out += toText(encode(action, pointId, current, epochToIso(t)))
        return out
    }

    // --- rekord ---

    private fun record(action: Action, r: AidRecord, pointId: String, created: Long): ByteArray {
        if (r.pointId != pointId) throw AidPacketException("wszystkie rekordy paczki muszą pochodzić z jednego punktu")
        val res = action.resources.indexOfFirst { it.code == r.resource }
        if (res < 0 || res > 15) throw AidPacketException("nieznany zasób: ${r.resource}")
        if (action.points.size > 255) throw AidPacketException("za dużo punktów")
        val out = Bytes()
        out.add((KINDS.indexOf(r.kind) shl 6) or (SOURCES.indexOf(r.source) shl 4) or res)
        out.add(uuidBytes(r.id))
        val fp = runCatching { Fingerprint.b64uDecode(r.fp) }.getOrNull()
        if (fp == null || fp.size != 16 || Fingerprint.b64uEncode(fp) != r.fp) {
            throw AidPacketException("fp musi mieć 22 znaki base64url")
        }
        out.add(fp)
        out.add(varint(zigzag(created - isoToEpoch(r.deviceTs))))
        if (r.kind == RecordKind.VOID) {
            out.add(uuidBytes(r.ref ?: throw AidPacketException("VOID wymaga ref")))
        } else if (r.ref != null) {
            throw AidPacketException("ref dozwolone tylko dla VOID")
        }
        return out.toByteArray()
    }

    private fun Bytes.header(action: Action, pointId: String, created: Long, complete: Boolean) {
        val point = action.points.indexOfFirst { it.id == pointId }
        if (point < 0) throw AidPacketException("nieznany punkt: $pointId")
        if (created < 0 || created > 0xFFFFFFFFL) throw AidPacketException("czas poza zakresem")
        add(VERSION)
        add(tag(action))
        add(point)
        add((created shr 24).toInt() and 0xFF)
        add((created shr 16).toInt() and 0xFF)
        add((created shr 8).toInt() and 0xFF)
        add(created.toInt() and 0xFF)
        add(if (complete) FLAG_COMPLETE else 0)
    }

    private fun createdEpoch(records: List<AidRecord>, created: String?): Long = when {
        created != null -> isoToEpoch(created)
        records.isNotEmpty() -> records.maxOf { isoToEpoch(it.deviceTs) }
        else -> isoToEpoch(nowIso())
    }

    // --- pomocnicze ---

    private class Bytes {
        private val list = ArrayList<Byte>()
        fun add(b: Int) { list += b.toByte() }
        fun add(bytes: ByteArray) { for (b in bytes) list += b }
        fun toByteArray() = list.toByteArray()
    }

    private fun Byte.u() = toInt() and 0xFF

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    private fun zigzag(n: Long) = (n shl 1) xor (n shr 63)
    private fun unzigzag(n: Long) = (n ushr 1) xor -(n and 1)

    private fun varint(value: Long): ByteArray {
        val out = Bytes()
        var n = value
        while (true) {
            val b = (n and 0x7F).toInt()
            n = n ushr 7
            if (n == 0L) { out.add(b); return out.toByteArray() }
            out.add(b or 0x80)
        }
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int> {
        var n = 0L
        var shift = 0
        var i = start
        while (true) {
            if (i >= data.size || shift > 63) throw AidPacketException("uszkodzona paczka (varint)")
            val b = data[i++].u()
            n = n or ((b and 0x7F).toLong() shl shift)
            shift += 7
            if (b and 0x80 == 0) return n to i
        }
    }

    private fun uuidBytes(s: String): ByteArray {
        if (!UUID_RE.matches(s)) throw AidPacketException("id/ref musi być UUID małymi literami z myślnikami")
        val hex = s.replace("-", "")
        return ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun uuidString(b: ByteArray): String {
        val hex = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}"
    }

    /** "2026-12-06T09:14:03Z" → sekundy od 1970 (tylko taki format zapisuje telefon: nowIso). */
    fun isoToEpoch(ts: String): Long {
        val m = TS_RE.matchEntire(ts) ?: throw AidPacketException("czas musi mieć postać RRRR-MM-DDTGG:MM:SSZ")
        val (y, mo, d, h, mi, s) = m.destructured
        val epoch = daysFromCivil(y.toLong(), mo.toInt(), d.toInt()) * 86_400 +
            h.toInt() * 3_600 + mi.toInt() * 60 + s.toInt()
        if (epochToIso(epoch) != ts) throw AidPacketException("nieprawidłowa data: $ts") // np. 31 lutego
        return epoch
    }

    fun epochToIso(epoch: Long): String {
        val days = epoch.floorDiv(86_400L)
        val secs = epoch.mod(86_400L)
        val (y, m, d) = civilFromDays(days)
        fun p(v: Long) = v.toString().padStart(2, '0')
        return "${y.toString().padStart(4, '0')}-${p(m)}-${p(d)}T${p(secs / 3600)}:${p(secs / 60 % 60)}:${p(secs % 60)}Z"
    }

    // Algorytm H. Hinnanta (kalendarz gregoriański, dni od 1970-01-01).
    private fun daysFromCivil(y0: Long, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = (m + 9) % 12
        val doy = (153 * mp + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    private fun civilFromDays(z0: Long): Triple<Long, Long, Long> {
        val z = z0 + 719_468
        val era = (if (z >= 0) z else z - 146_096) / 146_097
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        return Triple(if (m <= 2) yoe + era * 400 + 1 else yoe + era * 400, m, d)
    }
}

/** Wynik wczytania paczek na ekranie. */
internal data class PacketImportResult(
    val packets: Int,
    val newRecords: Int,
    val fromPoints: List<String>,
    val ownSkipped: Int,
    val errors: List<String>,
)

/** Wysyłka i odbiór paczek dla profilu punktu, na danych z AidStore (bez zmian w AidStore). */
internal class AidPacketService(
    private val store: AidStore,
    private val action: suspend () -> Action = { AidConfig.action() },
) {
    /** Wszystkie własne rekordy profilu jako paczki tekstowe po [maxChars] znaków. */
    suspend fun export(pointId: String, maxChars: Int): List<String> {
        val own = store.records(pointId).filter { it.pointId == pointId }
        if (own.isEmpty()) return emptyList()
        return AidPacket.textFrames(action(), pointId, own, maxChars, created = nowIso())
    }

    /**
     * Wczytuje paczki z tekstu do profilu [pointId]: dopisuje rekordy innych punktów (bez dubli).
     * Nie zmienia kursora ani świeżości („dane z punktu B”): paczka z kilku SMS-ów może dojść niepełna,
     * więc ŻÓŁTY dla drogich zasobów zostaje do synchronizacji HTTP (nigdy fałszywy ZIELONY).
     */
    suspend fun import(pointId: String, text: String): PacketImportResult {
        val a = action()
        val texts = AidPacket.extract(text)
        val errors = mutableListOf<String>()
        val received = mutableListOf<AidRecord>()
        val from = linkedSetOf<String>()
        var own = 0
        for (t in texts) {
            val p = try {
                AidPacket.fromText(a, t)
            } catch (e: AidPacketException) {
                errors += e.message ?: "błąd paczki"
                continue
            }
            if (p.pointId == pointId) { own++; continue }
            from += p.pointId
            received += p.records
        }
        val known = store.records(pointId).mapTo(HashSet()) { it.id }
        val fresh = received.filter { it.id !in known }.distinctBy { it.id }.size
        if (received.isNotEmpty()) {
            store.applySync(pointId, emptyList(), received, store.syncState(pointId).cursor, emptyMap())
        }
        return PacketImportResult(texts.size, fresh, from.toList(), own, errors)
    }
}
