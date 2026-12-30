package pl.plmed.telefon.modules.pairing

import kotlinx.coroutines.delay
import pl.plmed.telefon.modules.server.ServerSettings

/** Krok pokazywany na ekranie. */
enum class PairingStep { FETCH, APPLY, SEND, WAIT }

sealed interface PairingOutcome {
    data class Paired(val clinic: String) : PairingOutcome
    data class Failed(val problem: PairingProblem, val detail: String? = null) : PairingOutcome
}

/** Strona telefonu - w testach jednostkowych zastepowana atrapa. */
interface PairingPhone {
    /** Nowe haslo obowiazuje od razu, ale nie jest zapisane ([ServerSettings.tryPassword]). */
    fun tryPassword(password: String)
    fun keepPassword()
    fun revertPassword()

    /** Uruchamia usluge, jesli nie dziala; false - nie wstala. */
    suspend fun startService(): Boolean

    fun wifiAddress(): String?
    fun data(ip: String): PhoneData

    /** PL-Med potwierdzil polaczenie. */
    fun paired(clinic: String)
}

/**
 * PL-Med T1c: przebieg parowania (kontrakt par. 8, kroki telefonu 2, 3 i 6). Bez zaleznosci od Androida.
 *
 * Haslo: do udanego `POST .../phone` kazdy blad przywraca poprzednie (zamkniecie aplikacji tez - nowe jest wtedy
 * tylko w pamieci). Od tej chwili PL-Med zna nowe haslo, wiec zostaje, takze przy zlym wyniku albo jego braku.
 */
internal class PairingFlow(
    private val host: PairingHost,
    private val phone: PairingPhone,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    /** [onStep]: krok i pozostale sekundy (tylko przy [PairingStep.WAIT], inaczej 0). */
    suspend fun run(code: ScannedCode.Telefon, onStep: (PairingStep, Int) -> Unit): PairingOutcome = try {
        onStep(PairingStep.FETCH, 0)
        val settings = host.settings(code)
        if (settings.port != ServerSettings.PORT || settings.password.length < MIN_PASSWORD) {
            throw PairingException(PairingProblem.BAD_SETTINGS)
        }
        val result = handOver(code, settings.password, onStep) ?: awaitResult(code, onStep)
        if (result.ok) {
            phone.paired(settings.clinic)
            PairingOutcome.Paired(settings.clinic)
        } else {
            PairingOutcome.Failed(PairingProblem.REFUSED, result.message)
        }
    } catch (e: PairingException) {
        PairingOutcome.Failed(e.problem, e.detail)
    }

    /** Nowe haslo, usluga, dane telefonu na host. Zwraca wynik PL-Med, jesli host podal go juz tutaj. */
    private suspend fun handOver(
        code: ScannedCode.Telefon,
        password: String,
        onStep: (PairingStep, Int) -> Unit,
    ): PairingHost.Result? {
        onStep(PairingStep.APPLY, 0)
        var delivered = false
        try {
            phone.tryPassword(password)
            if (!phone.startService()) throw PairingException(PairingProblem.SERVICE_NOT_STARTED)
            val ip = phone.wifiAddress() ?: throw PairingException(PairingProblem.NO_WIFI)
            onStep(PairingStep.SEND, 0)
            val result = send(code, phone.data(ip))
            delivered = true
            phone.keepPassword()
            return result
        } finally {
            if (!delivered) phone.revertPassword()
        }
    }

    /**
     * Blad przy POST nie mowi, czy host zapisal dane (mogla przepasc sama odpowiedz). Cofniecie hasla, ktore PL-Med
     * juz dostal, zepsuloby parowanie, wiec rozstrzyga stan wpisu na hoscie. Gdy go nie ma skad wziac - jak przy bledzie.
     */
    private suspend fun send(code: ScannedCode.Telefon, data: PhoneData): PairingHost.Result? {
        val failure = try {
            host.sendPhone(code, data)
            return null
        } catch (e: PairingException) {
            e
        }
        if (failure.problem == PairingProblem.CODE_INVALID || failure.problem == PairingProblem.RATE_LIMITED) throw failure
        repeat(STATE_ATTEMPTS) { attempt ->
            if (attempt > 0) pause(POLL_MS)
            val state = stateOrNull(code) { throw failure }
            if (state != null) return if (state.phoneReceived) state.result else throw failure
        }
        throw failure
    }

    private suspend fun awaitResult(code: ScannedCode.Telefon, onStep: (PairingStep, Int) -> Unit): PairingHost.Result {
        val deadline = clock() + RESULT_LIMIT_MS
        while (true) {
            val left = deadline - clock()
            if (left <= 0) break
            onStep(PairingStep.WAIT, ((left + 999) / 1000).toInt())
            pause(minOf(POLL_MS, left))
            // wpis znikl: wygasl albo odpowiedz z wynikiem przepadla po drodze - wynik jest juz tylko w PL-Med
            stateOrNull(code) { throw PairingException(PairingProblem.NOT_CONFIRMED) }?.result?.let { return it }
        }
        throw PairingException(PairingProblem.NOT_CONFIRMED)
    }

    /** null - chwilowy blad (siec, host), mozna pytac dalej; [onGone] - host nie zna juz tego kodu. */
    private inline fun stateOrNull(code: ScannedCode.Telefon, onGone: () -> Nothing): PairingHost.State? = try {
        host.state(code)
    } catch (e: PairingException) {
        if (e.problem == PairingProblem.CODE_INVALID) onGone()
        null
    }

    companion object {
        const val MIN_PASSWORD = 8
        const val POLL_MS = 2_000L
        const val RESULT_LIMIT_MS = 120_000L
        private const val STATE_ATTEMPTS = 3
    }
}
