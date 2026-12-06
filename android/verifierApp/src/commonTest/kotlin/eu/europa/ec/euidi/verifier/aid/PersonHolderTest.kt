// A5: dane z portfela → osoba; format daty → RRRR-MM-DD.
package eu.europa.ec.euidi.verifier.aid

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PersonHolderTest {

    @AfterTest
    fun clear() = PersonHolder.clear()

    @Test
    fun birthDateFormats() {
        for (s in listOf("1985-12-31", "31.12.1985", "31-12-1985", "31/12/1985", " 1985-12-31 ", "1985-12-31T00:00:00Z")) {
            assertEquals("1985-12-31", BirthDate.normalize(s), s)
        }
        assertEquals("1972-07-05", BirthDate.normalize("5.7.1972"))
        assertEquals("2000-02-29", BirthDate.normalize("29.02.2000"))
    }

    @Test
    fun badBirthDates() {
        for (s in listOf("", "1985", "31 Dec 1985", "1985-13-01", "31.02.1985", "29.02.1900")) {
            assertFailsWith<IllegalArgumentException>(s) { BirthDate.normalize(s) }
        }
    }

    @Test
    fun walletClaimsToPersonGivesSameFingerprintAsVector() {
        val p = PersonHolder.fromWalletClaims(
            mapOf("family_name" to "Żółć-Ślązak", "given_name" to "Łukasz", "birth_date" to "1985-12-31")
        ).getOrThrow()
        assertEquals(IdSource.EUDI, p.source)
        val key = Fingerprint.b64uDecode("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8")
        assertEquals("xWZ_nr7YnCSQXch4YXHIQQ", Fingerprint.fingerprint(key, p.familyName, p.givenName, p.birthDate))
    }

    private val key = Fingerprint.b64uDecode("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8")
    private fun fp(p: Person) = Fingerprint.fingerprint(key, p.familyName, p.givenName, p.birthDate)

    /** Wektory MRZ z shared/fp_vectors.json, pola tak, jak może je oddać JMRTD (z „<” albo spacjami). */
    @Test
    fun mrzToPersonMatchesVectors() {
        val cases = listOf(
            Triple("NOWAK", "ANNA<MARIA", "720715") to "mjXzP_qLEj9dI9FrHHuI2A",
            Triple("NOWAK", "ANNA MARIA", "720715") to "mjXzP_qLEj9dI9FrHHuI2A",
            Triple("ZOLC<SLAZAK", "LUKASZ", "851231") to "xWZ_nr7YnCSQXch4YXHIQQ",
            Triple("ZOLC SLAZAK", "LUKASZ<<<<", "851231") to "xWZ_nr7YnCSQXch4YXHIQQ",
            Triple("KOWALSKA", "ZOFIA", "050310") to "pzLByMSxRjAWCWaTQJ4pHQ",
        )
        for ((mrz, expected) in cases) {
            val p = PersonHolder.fromMrz(mrz.first, mrz.second, mrz.third, currentYear = 2026).getOrThrow()
            assertEquals(IdSource.EID_NFC, p.source)
            assertEquals(expected, fp(p), mrz.toString())
        }
    }

    /** Ta sama osoba z portfela i z e-dowodu → ten sam odcisk (sedno demo). */
    @Test
    fun walletAndEidSamePerson() {
        val wallet = PersonHolder.fromWalletClaims(
            mapOf("family_name" to "Żółć-Ślązak", "given_name" to "Łukasz", "birth_date" to "1985-12-31")
        ).getOrThrow()
        val eid = PersonHolder.fromMrz("ZOLC<SLAZAK", "LUKASZ", "851231", currentYear = 2026).getOrThrow()
        assertEquals(fp(wallet), fp(eid))
    }

    @Test
    fun mrzMissingNameOrBadDateFails() {
        assertTrue(PersonHolder.fromMrz("NOWAK", "<<<", "720715").isFailure)
        assertTrue(PersonHolder.fromMrz("NOWAK", "ANNA", "72071").isFailure)
    }

    @Test
    fun missingClaimFails() {
        assertTrue(PersonHolder.fromWalletClaims(mapOf("family_name" to "Nowak", "given_name" to "Anna")).isFailure)
    }

    @Test
    fun setFailClear() {
        PersonHolder.set(Person("Nowak", "Anna", "1972-07-15", IdSource.MANUAL))
        PersonHolder.fail("x")
        assertNull(PersonHolder.person)
        assertEquals("x", PersonHolder.error)
        PersonHolder.clear()
        assertNull(PersonHolder.error)
    }
}
