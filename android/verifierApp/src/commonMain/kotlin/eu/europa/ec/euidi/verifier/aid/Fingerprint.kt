// A1: odcisk v1 (docs/KONTRAKTY.md §4). Wierne tłumaczenie shared/fp.py: musi dawać te same wyniki.
// Dane osobowe przechodzą tu tylko w pamięci; niczego nie logujemy.
package eu.europa.ec.euidi.verifier.aid

import kotlin.io.encoding.Base64

internal object Fingerprint {

    private val NON_ALNUM = Regex("[^A-Z0-9]+")
    private val ISO_DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val YYMMDD = Regex("[0-9]{6}")

    /** N(x): Ł→L, ł→l, NFKD bez diakrytyków, WIELKIE, wszystko poza A–Z/0–9 → jedna spacja, przytnij. */
    fun norm(s: String): String {
        val noL = s.replace('Ł', 'L').replace('ł', 'l')
        // uppercase() w Kotlinie jest niezależne od języka telefonu (Locale.ROOT).
        return stripDiacritics(noL).uppercase().replace(NON_ALNUM, " ").trim()
    }

    /** Pierwszy wyraz po normalizacji („Anna Maria” → „ANNA”). */
    fun firstWord(s: String): String {
        val n = norm(s)
        return if (n.isEmpty()) "" else n.split(" ")[0]
    }

    /** "v1|NAZWISKO|IMIE|RRRR-MM-DD" */
    fun canonical(family: String, given: String, birthDate: String): String {
        require(ISO_DATE.matches(birthDate)) { "birth_date: RRRR-MM-DD" }
        return "v1|${norm(family)}|${firstWord(given)}|$birthDate"
    }

    /** base64url(HMAC-SHA256(klucz, canonical)[0:16]) bez „=”, 22 znaki. */
    fun fingerprint(key: ByteArray, family: String, given: String, birthDate: String): String {
        val digest = hmacSha256(key, canonical(family, given, birthDate).encodeToByteArray())
        return b64uEncode(digest.copyOf(16))
    }

    /** 'NOWAK<<ANNA<MARIA' → ("NOWAK", "ANNA MARIA") */
    fun mrzNames(field: String): Pair<String, String> {
        val sep = field.indexOf("<<")
        val fam = if (sep < 0) field else field.substring(0, sep)
        val giv = if (sep < 0) "" else field.substring(sep + 2)
        return fam.replace('<', ' ').trim() to giv.replace('<', ' ').trim()
    }

    /** RRMMDD → RRRR-MM-DD; rok > bieżący dwucyfrowy → 19RR, inaczej 20RR. */
    fun mrzDate(yymmdd: String, currentYear: Int = nowIso().take(4).toInt()): String {
        require(YYMMDD.matches(yymmdd)) { "MRZ: RRMMDD" }
        val yy = yymmdd.take(2).toInt()
        val year = if (yy > currentYear % 100) 1900 + yy else 2000 + yy
        return "$year-${yymmdd.substring(2, 4)}-${yymmdd.substring(4, 6)}"
    }

    fun b64uDecode(s: String): ByteArray =
        Base64.UrlSafe.decode(s + "=".repeat((4 - s.length % 4) % 4))

    fun b64uEncode(bytes: ByteArray): String = Base64.UrlSafe.encode(bytes).trimEnd('=')
}
