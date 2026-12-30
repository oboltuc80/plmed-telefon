package pl.plmed.telefon.modules.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** PL-Med T1c (zlecenie par. 2, kontrakt par. 8): rozbior zeskanowanego kodu QR. */
class ScannedCodeTest {
    private val hub = "https://hub.pl-med.pl/bramka-sms"
    private val qr = "$hub/telefon/QFVSAZ"

    private fun invisible(vararg codes: Int) = codes.map { it.toChar() }.joinToString("")

    private fun assertTelefon(base: String, code: String, raw: String) {
        val parsed = ScannedCode.parse(raw)
        assertTrue("dla ${visible(raw)}: $parsed", parsed is ScannedCode.Telefon)
        parsed as ScannedCode.Telefon
        assertEquals("baza dla ${visible(raw)}", base, parsed.base)
        assertEquals("kod dla ${visible(raw)}", code, parsed.code)
    }

    @Test
    fun codeForThisApp() {
        assertTelefon(hub, "QFVSAZ", qr)
        assertTelefon(hub, "QFVSAZ", "$hub/telefon/qfvsaz")
        assertTelefon(hub, "QFVSAZ", "HTTPS://HUB.PL-MED.PL/bramka-sms/telefon/QFVSAZ")
        assertTelefon("https://pl-med.pl", "RSVA23", "https://pl-med.pl/telefon/RSVA23")
        assertTelefon("https://test.hub.pl-med.pl:8443/x", "RSVA23", "https://test.hub.pl-med.pl:8443/x/telefon/RSVA23")
    }

    @Test
    fun invisibleCharactersAndSpacesIgnored() {
        assertTelefon(hub, "QFVSAZ", invisible(0xFEFF) + qr)
        assertTelefon(hub, "QFVSAZ", " " + invisible(0x200B, 0x200C, 0x200D, 0x2060) + qr + "\r\n")
        assertTelefon(hub, "QFVSAZ", "$hub/telefon/QFV" + invisible(0x200B) + "SAZ")
    }

    @Test
    fun smsGatewayCode() {
        for (raw in listOf("$hub/pair/QFVSAZ", invisible(0xFEFF) + "$hub/pair/QFVSAZ", "https://pl-med.pl/pair/QFVSAZ")) {
            assertEquals("dla ${visible(raw)}", ScannedCode.SmsGateway, ScannedCode.parse(raw))
        }
    }

    @Test
    fun everythingElseIsNotPlmedCode() {
        for (raw in listOf(
            "https://evil.example.com/bramka-sms/telefon/QFVSAZ", // obcy host
            "https://evil.example.com/bramka-sms/pair/QFVSAZ",
            "https://pl-med.pl.evil.com/telefon/QFVSAZ",
            "https://evilpl-med.pl/telefon/QFVSAZ",
            "https://hub.pl-med.pl@evil.com/telefon/QFVSAZ",
            "https://evil@hub.pl-med.pl/telefon/QFVSAZ",
            "http://hub.pl-med.pl/bramka-sms/telefon/QFVSAZ", // bez https
            "http://hub.pl-med.pl/bramka-sms/pair/QFVSAZ",
            "//hub.pl-med.pl/bramka-sms/telefon/QFVSAZ",
            "ftp://hub.pl-med.pl/telefon/QFVSAZ",
            "$hub/QFVSAZ", // brak /telefon/
            "$hub/telefon/QFVSA", // 5 znakow
            "$hub/telefon/QFVSAZZ", // 7 znakow
            "$hub/telefon/QFVS0I", // znaki spoza alfabetu kodu
            "$hub/telefon/QFV-SAZ",
            "$hub/telefon/QFVSAZ/phone",
            "$hub/telefon/QFVSAZ?x=1",
            "$hub/telefon/QFVSAZ#x",
            "$hub/telefon/",
            "QFVSAZ", // sam kod - nie da sie go wpisac recznie
            "QFV-SAZ",
            "WIFI:T:WPA;S:Klinika;P:haslo;;",
            "tel:600100200",
            "zwykly tekst ze spacjami",
            "",
            invisible(0xFEFF),
        )) {
            assertEquals("dla ${visible(raw)}", ScannedCode.Unknown, ScannedCode.parse(raw))
        }
    }

    private fun visible(s: String) = s.map { if (it.code in 0x20..0x7E) it.toString() else "<U+%04X>".format(it.code) }.joinToString("")
}
