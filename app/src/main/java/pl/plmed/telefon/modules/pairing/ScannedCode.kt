package pl.plmed.telefon.modules.pairing

import java.net.URI
import java.net.URISyntaxException

/**
 * PL-Med T1c: zeskanowany kod QR (kontrakt par. 8). Kod dla tej aplikacji ma postac
 * `https://hub.pl-med.pl/bramka-sms/telefon/<KOD>`. Bez zaleznosci od Androida, dlatego java.net.URI.
 */
sealed interface ScannedCode {
    /** Zapytania ida na [base]`/pair/`[code]. Zwykla klasa, nie data class - kod nie moze trafic do logu przez toString. */
    class Telefon(val base: String, val code: String) : ScannedCode

    /** Kod dla aplikacji PL-Med Bramka SMS (`/pair/<KOD>`): przestawilby telefon na haslo i port bramki. */
    data object SmsGateway : ScannedCode

    data object Unknown : ScannedCode

    companion object {
        private const val PLMED_HOST = "pl-med.pl"

        /** Jak na hoscie: 6 znakow bez 0, O, 1, I; wielkosc liter bez znaczenia. */
        private val TELEFON_PATH = Regex("^(.*)/telefon/([A-HJ-NP-Za-hj-np-z2-9]{6})$")

        /** BOM i znaki o zerowej szerokosci - starsze programy PL-Med dokladaly BOM na poczatku kodu QR. */
        private val INVISIBLE = setOf(0xFEFF, 0x200B, 0x200C, 0x200D, 0x2060)

        fun parse(raw: String): ScannedCode {
            val uri = try {
                URI(raw.filterNot { it.code in INVISIBLE }.trim())
            } catch (e: URISyntaxException) {
                return Unknown
            }
            val host = uri.host?.lowercase() ?: return Unknown
            val path = uri.rawPath ?: return Unknown
            if (!uri.scheme.equals("https", ignoreCase = true)) return Unknown
            if (host != PLMED_HOST && !host.endsWith(".$PLMED_HOST")) return Unknown
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return Unknown
            if (path.contains("/pair/")) return SmsGateway

            val (prefix, code) = TELEFON_PATH.matchEntire(path)?.destructured ?: return Unknown
            val port = if (uri.port == -1) "" else ":${uri.port}"
            return Telefon("https://$host$port$prefix", code.uppercase())
        }
    }
}
