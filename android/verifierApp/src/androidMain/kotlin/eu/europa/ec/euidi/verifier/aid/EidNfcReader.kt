// A8: e-dowód przez NFC: JMRTD PACE(CAN) → DG1 → MRZ (docs/PODZIAL_PRACY.md, KONTRAKTY §4).
// CAN i dane z MRZ istnieją tylko w pamięci; nic nie jest logowane ani zapisywane.
package eu.europa.ec.euidi.verifier.aid

import android.nfc.Tag
import android.nfc.tech.IsoDep
import net.sf.scuba.smartcards.CardServiceException
import net.sf.scuba.smartcards.IsoDepCardService
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.jmrtd.PACEKeySpec
import org.jmrtd.PassportService
import org.jmrtd.lds.CardAccessFile
import org.jmrtd.lds.PACEInfo
import org.jmrtd.lds.icao.DG1File
import java.io.IOException
import java.security.Security

/** Dane z MRZ (DG1). Bez danych osobowych w toString. */
internal class MrzData(
    val primaryIdentifier: String,   // nazwisko (z „<” albo spacjami)
    val secondaryIdentifier: String, // imiona
    val dateOfBirth: String,         // RRMMDD
) {
    override fun toString() = "MrzData(***)"
}

/** Błąd odczytu z komunikatem dla wolontariusza. */
internal class EidException(message: String) : Exception(message)

internal object EidNfcReader {

    @Volatile
    private var providerReady = false

    /**
     * Android ma okrojony „BC”; PACE na krzywych brainpool (dowody UE) wymaga pełnego BouncyCastle.
     * Podmieniamy go dopiero przy pierwszym odczycie e-dowodu.
     */
    private fun ensureBouncyCastle() {
        if (providerReady) return
        synchronized(this) {
            if (providerReady) return
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.insertProviderAt(BouncyCastleProvider(), 1)
            providerReady = true
        }
    }

    /** Blokujące: wołać poza wątkiem UI (callback trybu czytnika NFC działa w tle). */
    fun read(tag: Tag, can: String): MrzData {
        require(can.length == 6 && can.all { it.isDigit() }) { "CAN: 6 cyfr" }
        ensureBouncyCastle()
        val isoDep = IsoDep.get(tag) ?: throw EidException("To nie jest e-dowód (brak IsoDep)")
        isoDep.timeout = 10_000
        val card = IsoDepCardService(isoDep)
        try {
            card.open()
            val service = PassportService(
                card,
                PassportService.NORMAL_MAX_TRANSCEIVE_LENGTH,
                PassportService.DEFAULT_MAX_BLOCKSIZE,
                false,
                false,
            )
            service.open()

            val paceInfo = try {
                CardAccessFile(service.getInputStream(PassportService.EF_CARD_ACCESS, PassportService.DEFAULT_MAX_BLOCKSIZE))
                    .securityInfos.filterIsInstance<PACEInfo>().firstOrNull()
            } catch (e: CardServiceException) {
                null
            } ?: throw EidException("Dokument nie obsługuje PACE")

            try {
                service.doPACE(
                    PACEKeySpec.createCANKey(can),
                    paceInfo.objectIdentifier,
                    PACEInfo.toParameterSpec(paceInfo.parameterId),
                    null,
                )
            } catch (e: CardServiceException) {
                throw EidException("Nie udało się połączyć z dowodem. Sprawdź numer CAN.")
            }
            service.sendSelectApplet(true)

            val mrz = DG1File(service.getInputStream(PassportService.EF_DG1, PassportService.DEFAULT_MAX_BLOCKSIZE)).mrzInfo
            return MrzData(mrz.primaryIdentifier, mrz.secondaryIdentifier, mrz.dateOfBirth)
        } catch (e: EidException) {
            throw e
        } catch (e: IOException) {
            throw EidException("Dowód odsunięty za wcześnie. Przyłóż ponownie i trzymaj nieruchomo.")
        } catch (e: CardServiceException) {
            throw EidException("Przerwany odczyt. Przyłóż dowód ponownie i trzymaj nieruchomo.")
        } finally {
            runCatching { card.close() }
        }
    }
}
