package pl.plmed.telefon.modules.pairing

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import pl.plmed.telefon.BuildConfig
import pl.plmed.telefon.modules.connection.ConnectionService
import pl.plmed.telefon.modules.server.ServerService
import pl.plmed.telefon.modules.server.WebService
import pl.plmed.telefon.modules.server.phoneModel
import pl.plmed.telefon.modules.settings.GeneralSettings
import pl.plmed.telefon.modules.settings.KeyValueStorage
import pl.plmed.telefon.modules.settings.get
import java.util.concurrent.atomic.AtomicBoolean

sealed interface PairingState {
    data object Idle : PairingState
    data class Working(val step: PairingStep, val secondsLeft: Int = 0) : PairingState
    data class Finished(val outcome: PairingOutcome) : PairingState
}

/** Ostatnie udane parowanie kodem QR. */
class LastPairing(val clinic: String, val at: Long)

/**
 * PL-Med T1c: parowanie kodem QR po stronie Androida. Przebieg ([PairingFlow]) nalezy do aplikacji, nie do ekranu:
 * obrot, zgaszenie ekranu i wyjscie z aplikacji go nie przerywaja, a wynik czeka na powrot uzytkownika.
 */
class PairingService(
    private val context: Context,
    private val serverSvc: ServerService,
    private val connectionSvc: ConnectionService,
    private val general: GeneralSettings,
    private val storage: KeyValueStorage,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flow = PairingFlow(PairingHost(HttpsTransport()), Phone())
    private val permissionsDue = AtomicBoolean()

    private val _state = MutableStateFlow<PairingState>(PairingState.Idle)
    val state: StateFlow<PairingState> = _state

    val last: LastPairing?
        get() = storage.get<Long>(PAIRED_AT)?.let { LastPairing(storage.get<String>(PAIRED_CLINIC).orEmpty(), it) }

    /** Tekst z kodu QR (watek glowny). W trakcie parowania nic nie robi. */
    fun start(scanned: String) {
        if (_state.value is PairingState.Working) return
        when (val code = ScannedCode.parse(scanned)) {
            is ScannedCode.Telefon -> run(code)
            ScannedCode.SmsGateway -> reject(PairingProblem.SMS_GATEWAY_CODE)
            ScannedCode.Unknown -> reject(PairingProblem.NOT_PLMED_CODE)
        }
    }

    /** Parowanie nie ruszylo - zdanie do pokazania na ekranie. */
    fun reject(problem: PairingProblem) {
        _state.value = PairingState.Finished(PairingOutcome.Failed(problem))
    }

    /** Uzytkownik wyszedl z ekranu, wynik juz widzial. */
    fun clearOutcome() = _state.update { if (it is PairingState.Finished) PairingState.Idle else it }

    /** Raz po kazdym udanym parowaniu: ekran ma poprosic o brakujace uprawnienia. */
    fun takePermissionsDue(): Boolean = permissionsDue.getAndSet(false)

    private fun run(code: ScannedCode.Telefon) {
        _state.value = PairingState.Working(PairingStep.FETCH)
        scope.launch {
            val outcome = try {
                flow.run(code) { step, seconds -> _state.value = PairingState.Working(step, seconds) }
            } catch (e: Exception) {
                Log.e(TAG, "Pairing failed: ${e.javaClass.simpleName}")
                PairingOutcome.Failed(PairingProblem.HOST_ERROR)
            }
            _state.value = PairingState.Finished(outcome)
        }
    }

    private inner class Phone : PairingPhone {
        private val settings = serverSvc.settings

        override fun tryPassword(password: String) = settings.tryPassword(password)

        override fun keepPassword() {
            if (!settings.keepPassword()) Log.e(TAG, "Password not saved")
        }

        override fun revertPassword() = settings.revertPassword()

        override suspend fun startService(): Boolean {
            if (WebService.running.value) return true
            val started = try {
                serverSvc.start(context)
            } catch (e: Exception) {
                Log.e(TAG, "Service start failed: ${e.javaClass.simpleName}")
                false
            }
            return started && withTimeoutOrNull(SERVICE_START_MS) { WebService.running.first { it } } != null
        }

        override fun wifiAddress(): String? = connectionSvc.getWifiIP()

        override fun data(ip: String) = PhoneData(
            ip = ip,
            port = settings.port,
            username = settings.username,
            deviceId = settings.deviceId.orEmpty(),
            model = phoneModel(),
            appVersion = BuildConfig.VERSION_NAME,
        )

        override fun paired(clinic: String) {
            general.autostart = true
            storage.set(PAIRED_CLINIC, clinic)
            storage.set(PAIRED_AT, System.currentTimeMillis())
            permissionsDue.set(true)
        }
    }

    companion object {
        private const val TAG = "PlmedTelefon"
        private const val SERVICE_START_MS = 15_000L
        private const val PAIRED_CLINIC = "clinic"
        private const val PAIRED_AT = "at"
    }
}
