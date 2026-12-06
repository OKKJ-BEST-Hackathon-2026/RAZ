// A5: osoba z weryfikacji, TYLKO W PAMIĘCI (docs/PODZIAL_PRACY.md, CLAUDE.md).
// Ustawiana po skanie portfela / wpisie ręcznym, czytana przez ekran wyniku, czyszczona po wyjściu z niego.
// Nigdy nie zapisywana na dysk ani do logów.
package eu.europa.ec.euidi.verifier.aid

internal object PersonHolder {

    /** Osoba do pokazania na ekranie wyniku albo null. */
    var person: Person? = null
        private set

    /** Komunikat, gdy dane z dokumentu nie nadają się do odcisku (np. brak pola). */
    var error: String? = null
        private set

    fun set(p: Person) {
        person = p
        error = null
    }

    fun fail(message: String) {
        person = null
        error = message
    }

    fun clear() {
        person = null
        error = null
    }

    /** Pola PID z portfela (ConfigProvider: family_name, given_name, birth_date) → osoba. */
    fun fromWalletClaims(claims: Map<String, String>): Result<Person> = runCatching {
        val family = claims["family_name"]?.trim().orEmpty()
        val given = claims["given_name"]?.trim().orEmpty()
        val birth = claims["birth_date"]?.trim().orEmpty()
        require(family.isNotEmpty() && given.isNotEmpty() && birth.isNotEmpty()) {
            "Portfel nie przekazał nazwiska, imienia lub daty urodzenia"
        }
        Person(family, given, BirthDate.normalize(birth), IdSource.EUDI)
    }

    /**
     * MRZ z e-dowodu (DG1) → osoba (KONTRAKTY §4, jak mrz_names/mrz_date w shared/fp.py).
     * [primary]/[secondary] mogą mieć „<” albo spacje (zależnie od JMRTD); [yymmdd] to RRMMDD.
     */
    fun fromMrz(primary: String, secondary: String, yymmdd: String, currentYear: Int? = null): Result<Person> =
        runCatching {
            val family = primary.replace('<', ' ').trim()
            val given = secondary.replace('<', ' ').trim()
            require(family.isNotEmpty() && given.isNotEmpty()) { "Dowód nie zawiera nazwiska lub imienia" }
            val birth = if (currentYear != null) Fingerprint.mrzDate(yymmdd, currentYear) else Fingerprint.mrzDate(yymmdd)
            Person(family, given, birth, IdSource.EID_NFC)
        }
}

/** Data urodzenia z portfela lub wpisu ręcznego → RRRR-MM-DD (KONTRAKTY §4). */
internal object BirthDate {

    private val ISO = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})""") // 1985-12-31, też z czasem po dacie
    private val DMY = Regex("""^(\d{1,2})[./-](\d{1,2})[./-](\d{4})$""") // 31.12.1985, 31-12-1985, 31/12/1985

    fun normalize(raw: String): String {
        val s = raw.trim()
        val (y, m, d) = ISO.find(s)?.destructured?.let { (y, m, d) -> Triple(y, m, d) }
            ?: DMY.matchEntire(s)?.destructured?.let { (d, m, y) -> Triple(y, m, d) }
            ?: throw IllegalArgumentException("Nieznany format daty urodzenia")
        val month = m.toInt()
        val day = d.toInt()
        require(month in 1..12 && day in 1..daysIn(y.toInt(), month)) { "Niepoprawna data urodzenia" }
        return "$y-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"
    }

    private fun daysIn(year: Int, month: Int): Int = when (month) {
        2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
}
