// A1: wektory z shared/fp_vectors.json (docs/PODZIAL_PRACY.md). Przy zmianie wektorów wkleić je tu ponownie.
package eu.europa.ec.euidi.verifier.aid

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FingerprintTest {

    private val key = Fingerprint.b64uDecode("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8")

    /** Jak w fp_vectors.json: MRZ liczone względem 2026-12-06. */
    private val mrzYear = 2026

    private data class Vec(
        val id: String,
        val family: String,
        val given: String,
        val birth: String,
        val canonical: String,
        val fp: String,
    )

    private data class MrzVec(
        val id: String,
        val names: String,
        val birth: String,
        val canonical: String,
        val fp: String,
    )

    private val vectors = listOf(
        Vec("portfel-ascii", "Kowalski", "Jan", "1960-02-01",
            "v1|KOWALSKI|JAN|1960-02-01", "1n4qMAH1oJXtyq6ErZRRbQ"),
        Vec("portfel-polskie", "Żółć-Ślązak", "Łukasz", "1985-12-31",
            "v1|ZOLC SLAZAK|LUKASZ|1985-12-31", "xWZ_nr7YnCSQXch4YXHIQQ"),
        Vec("reczny-bez-ogonkow", "zolc slazak", "lukasz", "1985-12-31",
            "v1|ZOLC SLAZAK|LUKASZ|1985-12-31", "xWZ_nr7YnCSQXch4YXHIQQ"),
        Vec("portfel-dwa-imiona", "Nowak", "Anna Maria", "1972-07-15",
            "v1|NOWAK|ANNA|1972-07-15", "mjXzP_qLEj9dI9FrHHuI2A"),
        Vec("reczny-spacje-male", "  nowak ", " anna ", "1972-07-15",
            "v1|NOWAK|ANNA|1972-07-15", "mjXzP_qLEj9dI9FrHHuI2A"),
        Vec("inna-data", "Nowak", "Anna", "1972-07-16",
            "v1|NOWAK|ANNA|1972-07-16", "KxC0twgy3jN5v3hgKWfkmA"),
        Vec("apostrof", "O'Brien", "Seán", "1990-01-01",
            "v1|O BRIEN|SEAN|1990-01-01", "cZBNWjDMNYFjVMInW4PC0w"),
    )

    private val mrzVectors = listOf(
        MrzVec("mrz-dwa-imiona", "NOWAK<<ANNA<MARIA", "720715",
            "v1|NOWAK|ANNA|1972-07-15", "mjXzP_qLEj9dI9FrHHuI2A"),
        MrzVec("mrz-myslnik", "ZOLC<SLAZAK<<LUKASZ", "851231",
            "v1|ZOLC SLAZAK|LUKASZ|1985-12-31", "xWZ_nr7YnCSQXch4YXHIQQ"),
        MrzVec("mrz-rok-2000+", "KOWALSKA<<ZOFIA", "050310",
            "v1|KOWALSKA|ZOFIA|2005-03-10", "pzLByMSxRjAWCWaTQJ4pHQ"),
    )

    @Test
    fun walletAndManualVectors() {
        for (v in vectors) {
            assertEquals(v.canonical, Fingerprint.canonical(v.family, v.given, v.birth), "canonical ${v.id}")
            assertEquals(v.fp, Fingerprint.fingerprint(key, v.family, v.given, v.birth), "fp ${v.id}")
        }
    }

    @Test
    fun mrzVectors() {
        for (v in mrzVectors) {
            val (family, given) = Fingerprint.mrzNames(v.names)
            val birth = Fingerprint.mrzDate(v.birth, mrzYear)
            assertEquals(v.canonical, Fingerprint.canonical(family, given, birth), "canonical ${v.id}")
            assertEquals(v.fp, Fingerprint.fingerprint(key, family, given, birth), "fp ${v.id}")
        }
    }

    @Test
    fun allTenVectorsCovered() {
        assertEquals(10, vectors.size + mrzVectors.size)
    }

    @Test
    fun fingerprintHas22Chars() {
        assertEquals(22, Fingerprint.fingerprint(key, "Nowak", "Anna", "1972-07-15").length)
    }

    @Test
    fun rejectsBadDate() {
        assertFailsWith<IllegalArgumentException> { Fingerprint.canonical("Nowak", "Anna", "15.07.1972") }
    }
}
