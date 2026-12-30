package pl.plmed.telefon.modules.pairing

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.plmed.telefon.modules.pairing.FakePairingHost.Fault
import pl.plmed.telefon.modules.pairing.PairingOutcome.Failed
import pl.plmed.telefon.modules.pairing.PairingOutcome.Paired
import pl.plmed.telefon.modules.server.ServerSettings
import pl.plmed.telefon.modules.settings.FakePreferences
import pl.plmed.telefon.modules.settings.PreferencesStorage

/** PL-Med T1c (zlecenie par. 2): przebieg parowania na atrapie hosta, z prawdziwymi ustawieniami hasla. */
class PairingFlowTest {
    private val clock = FakeClock()
    private val host = FakePairingHost(clock)
    private val prefs = FakePreferences()
    private val settings = ServerSettings(PreferencesStorage(prefs, "server"))
    private val old = settings.password.value
    private val steps = ArrayList<PairingStep>()
    private val seconds = ArrayList<Int>()

    private inner class FakePhone : PairingPhone {
        var ip: String? = "192.168.1.20"
        var service: suspend () -> Boolean = { true }
        var duringSend: () -> Unit = {}
        var tried = 0
        var pairedClinic: String? = null

        override fun tryPassword(password: String) {
            tried++
            settings.tryPassword(password)
        }

        override fun keepPassword() {
            assertTrue(settings.keepPassword())
        }

        override fun revertPassword() = settings.revertPassword()
        override suspend fun startService(): Boolean = service()
        override fun wifiAddress(): String? = ip
        override fun data(ip: String): PhoneData {
            duringSend()
            return PhoneData(ip, settings.port, settings.username, "00000000abcdef120000019a00000000", "Samsung SM-TEST", "0.0.0-dev.8")
        }

        override fun paired(clinic: String) {
            pairedClinic = clinic
        }
    }

    private val phone = FakePhone()
    private val flow = PairingFlow(PairingHost(host), phone, clock = { clock.now }, pause = { clock.now += it })

    private fun pair(): PairingOutcome = runBlocking {
        flow.run(ScannedCode.Telefon(FakePairingHost.BASE, FakePairingHost.CODE)) { step, left ->
            if (steps.lastOrNull() != step) steps += step
            if (step == PairingStep.WAIT) seconds += left
        }
    }

    private fun afterRestart() = ServerSettings(PreferencesStorage(prefs, "server")).password.value

    private fun assertOldPassword() {
        assertEquals("obowiazuje poprzednie haslo", old, settings.password.value)
        assertEquals("poprzednie haslo po restarcie", old, afterRestart())
        assertNull(phone.pairedClinic)
    }

    private fun assertNewPassword() {
        assertEquals("obowiazuje nowe haslo", NEW, settings.password.value)
        assertEquals("nowe haslo po restarcie", NEW, afterRestart())
    }

    // --- udane parowanie ----------------------------------------------------------------------------------------

    @Test
    fun paired() {
        host.newCode()
        assertEquals(Paired("Klinika Testowa"), pair())
        assertNewPassword()
        assertEquals("Klinika Testowa", phone.pairedClinic)
        assertEquals(listOf(PairingStep.FETCH, PairingStep.APPLY, PairingStep.SEND, PairingStep.WAIT), steps)
        assertEquals(listOf("GET", "POST phone", "GET result", "GET result"), host.requests)
        val sent = host.phone!!
        assertEquals(setOf("ip", "port", "username", "device_id", "model", "app_version"), sent.keySet())
        assertEquals("192.168.1.20", sent["ip"].asString)
        assertEquals(8084, sent["port"].asInt)
        assertEquals("plmed", sent["username"].asString)
        assertEquals("00000000abcdef120000019a00000000", sent["device_id"].asString)
        assertFalse(host.exists)
    }

    @Test
    fun clinicNameMayBeMissing() {
        host.newCode(clinic = null)
        assertEquals(Paired(""), pair())
        assertNewPassword()
    }

    // --- odmowa przed zmiana hasla --------------------------------------------------------------------------------

    @Test
    fun badSettingsRefusedBeforePasswordChange() {
        for (create in listOf<() -> Unit>(
            { host.newCode(port = 8080) },
            { host.newCode(port = null) },
            { host.newCode(password = "Abc4567") }, // 7 znakow
            { host.newCode(password = null) },
        )) {
            create()
            assertEquals(Failed(PairingProblem.BAD_SETTINGS), pair())
        }
        assertEquals(0, phone.tried)
        assertFalse("POST phone" in host.requests)
        assertOldPassword()
        host.newCode(password = "Abcd5678") // 8 znakow - wystarczy
        assertEquals(Paired("Klinika Testowa"), pair())
    }

    @Test
    fun expiredCode() {
        host.newCode()
        clock.now += 601_000
        assertEquals(Failed(PairingProblem.CODE_INVALID), pair())
        assertEquals(0, phone.tried)
        assertOldPassword()
    }

    @Test
    fun attemptLimit() {
        host.newCode()
        host.missMany(30)
        assertEquals(Failed(PairingProblem.RATE_LIMITED), pair())
        assertEquals(0, phone.tried)
        assertOldPassword()
    }

    @Test
    fun noNetworkAtStart() {
        host.newCode()
        host.fault("GET", Fault.REQUEST_LOST)
        assertEquals(Failed(PairingProblem.NETWORK), pair())
        host.fault("GET", Fault.HTML)
        assertEquals(Failed(PairingProblem.HOST_ERROR), pair())
        assertEquals(0, phone.tried)
        assertOldPassword()
    }

    // --- cofniecie hasla: PL-Med nie dostal danych telefonu ---------------------------------------------------------

    @Test
    fun serviceNotStartedRevertsPassword() {
        host.newCode()
        phone.service = {
            assertEquals("nowe haslo obowiazuje od razu", NEW, settings.password.value)
            false
        }
        assertEquals(Failed(PairingProblem.SERVICE_NOT_STARTED), pair())
        assertEquals(1, phone.tried)
        assertEquals(listOf("GET"), host.requests)
        assertOldPassword()
    }

    @Test
    fun noWifiAddressRevertsPassword() {
        host.newCode()
        phone.ip = null
        assertEquals(Failed(PairingProblem.NO_WIFI), pair())
        assertEquals(1, phone.tried)
        assertEquals(listOf("GET"), host.requests)
        assertOldPassword()
        // ten sam kod dziala dalej po wlaczeniu Wi-Fi
        phone.ip = "192.168.1.20"
        assertEquals(Paired("Klinika Testowa"), pair())
        assertNewPassword()
    }

    @Test
    fun codeExpiredBeforePostRevertsPassword() {
        host.newCode()
        phone.duringSend = { host.expire() }
        assertEquals(Failed(PairingProblem.CODE_INVALID), pair())
        assertOldPassword()
    }

    @Test
    fun attemptLimitAtPostRevertsPassword() {
        host.newCode()
        phone.duringSend = { host.missMany(30) }
        assertEquals(Failed(PairingProblem.RATE_LIMITED), pair())
        assertOldPassword()
    }

    @Test
    fun postLostBeforeHostRevertsPassword() {
        host.newCode()
        host.fault("POST phone", Fault.REQUEST_LOST)
        assertEquals(Failed(PairingProblem.NETWORK), pair())
        assertEquals(listOf("GET", "POST phone", "GET result"), host.requests)
        assertNull(host.phone)
        assertOldPassword()
    }

    @Test
    fun hostStorageErrorRevertsPassword() {
        host.newCode()
        host.fault("POST phone", Fault.STORAGE)
        assertEquals(Failed(PairingProblem.HOST_ERROR, "Nie można zapisać stanu parowania"), pair())
        assertOldPassword()
    }

    @Test
    fun networkGoneForGoodAtPostRevertsPassword() {
        host.newCode()
        host.fault("POST phone", Fault.REQUEST_LOST)
        host.fault("GET result", Fault.REQUEST_LOST, Fault.REQUEST_LOST, Fault.REQUEST_LOST)
        assertEquals(Failed(PairingProblem.NETWORK), pair())
        assertEquals(3, host.requests.count { it == "GET result" })
        assertOldPassword()
    }

    /** Aplikacja zamknieta w trakcie: przerwany przebieg cofa haslo, a ubity proces ma na dysku poprzednie. */
    @Test
    fun closedBeforePostKeepsOldPassword() {
        host.newCode()
        phone.service = { awaitCancellation() }
        runBlocking {
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                flow.run(ScannedCode.Telefon(FakePairingHost.BASE, FakePairingHost.CODE)) { _, _ -> }
            }
            assertEquals(NEW, settings.password.value)
            assertEquals(old, afterRestart())
            job.cancelAndJoin()
        }
        assertOldPassword()
    }

    // --- PL-Med dostal dane telefonu: nowe haslo zostaje --------------------------------------------------------------

    @Test
    fun postReplyLostButHostHasPhone() {
        host.newCode()
        host.fault("POST phone", Fault.REPLY_LOST)
        assertEquals(Paired("Klinika Testowa"), pair())
        assertNewPassword()
        assertEquals(1, host.requests.count { it == "POST phone" })
    }

    /** Odpowiedz na POST przepadla, a PL-Med zdazyl odpowiedziec: wynik przychodzi razem ze stanem wpisu. */
    @Test
    fun postReplyLostAndPlmedAlreadyAnswered() {
        host.newCode()
        host.plmedAnswer = Triple(0L, true, "ok")
        host.fault("POST phone", Fault.REPLY_LOST)
        assertEquals(Paired("Klinika Testowa"), pair())
        assertEquals(listOf("GET", "POST phone", "GET result"), host.requests)
        assertNewPassword()
    }

    @Test
    fun badResultKeepsNewPassword() {
        host.newCode()
        host.plmedAnswer = Triple(3_000L, false, "Telefon nie odpowiada w sieci.")
        assertEquals(Failed(PairingProblem.REFUSED, "Telefon nie odpowiada w sieci."), pair())
        assertNewPassword()
        assertNull(phone.pairedClinic)
    }

    @Test
    fun badResultWithoutMessage() {
        host.newCode()
        host.plmedAnswer = Triple(0L, false, "")
        assertEquals(Failed(PairingProblem.REFUSED), pair())
        assertNewPassword()
    }

    @Test
    fun noConfirmationAfter120s() {
        host.newCode()
        host.plmedAnswer = null
        assertEquals(Failed(PairingProblem.NOT_CONFIRMED), pair())
        assertEquals(120_000L, clock.now)
        assertEquals("co 2 s", 60, host.requests.count { it == "GET result" })
        assertEquals(120, seconds.first())
        assertEquals(2, seconds.last())
        assertNewPassword()
        assertNull(phone.pairedClinic)
    }

    @Test
    fun resultReplyLost() {
        host.newCode()
        host.plmedAnswer = Triple(0L, true, "ok")
        host.fault("GET result", Fault.REPLY_LOST) // host skasowal wpis, wyniku juz nie odda
        assertEquals(Failed(PairingProblem.NOT_CONFIRMED), pair())
        assertNewPassword()
    }

    @Test
    fun codeExpiresWhileWaiting() {
        host.newCode()
        host.plmedAnswer = null
        clock.now += 570_000
        assertEquals(Failed(PairingProblem.NOT_CONFIRMED), pair())
        assertTrue("czas ${clock.now}", clock.now in 600_000L..604_000L)
        assertNewPassword()
    }

    @Test
    fun shortNetworkBreakWhileWaiting() {
        host.newCode()
        host.fault("GET result", Fault.REQUEST_LOST, Fault.HTML, Fault.STORAGE)
        assertEquals(Paired("Klinika Testowa"), pair())
        assertNewPassword()
    }

    /** PL-Med odpowiedzial (np. [Wroc]) miedzy pobraniem ustawien a danymi telefonu: wynik jest, choc stan to `phone`. */
    @Test
    fun plmedAnsweredBeforePhoneData() {
        host.newCode()
        host.plmedAnswer = null
        phone.duringSend = { host.plmedAnswersNow(false, "Parowanie przerwane w PL-Med.") }
        assertEquals(Failed(PairingProblem.REFUSED, "Parowanie przerwane w PL-Med."), pair())
        assertEquals(2_000L, clock.now)
        assertNewPassword()
    }

    companion object {
        private const val NEW = "NoweHaslo234567"
    }
}
