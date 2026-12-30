package pl.plmed.telefon

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import pl.plmed.telefon.databinding.ActivityMainBinding
import pl.plmed.telefon.modules.connection.ConnectionService
import pl.plmed.telefon.modules.pairing.PairingOutcome
import pl.plmed.telefon.modules.pairing.PairingProblem
import pl.plmed.telefon.modules.pairing.PairingService
import pl.plmed.telefon.modules.pairing.PairingState
import pl.plmed.telefon.modules.pairing.PairingStep
import pl.plmed.telefon.modules.server.ServerService
import pl.plmed.telefon.modules.server.WebService
import pl.plmed.telefon.modules.settings.GeneralSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * PL-Med T1: jedyny ekran - logotyp, stan uslugi, ostatni kontakt z PL-Med, adres / login / haslo, ostrzezenie
 * o uprawnieniach (jak W16 w Bramce SMS: sprawdzane przy kazdym powrocie na ekran), autostart, Uruchom / Zatrzymaj.
 * T1c: "Polacz z PL-Med" - parowanie kodem QR; przebieg prowadzi [PairingService], ekran tylko go pokazuje.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    private val serverSvc: ServerService by inject()
    private val generalSettings: GeneralSettings by inject()
    private val connectionSvc: ConnectionService by inject()
    private val pairingSvc: PairingService by inject()

    /** Od onStart do onStop: haslo i stan parowania na ekranie. */
    private var uiScope: CoroutineScope? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refreshState()
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val permissionsRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        refreshPermissions()
        // odmowa, o ktora Android juz nie zapyta (okno nie pokazuje sie) - informacje o aplikacji w ustawieniach
        val deniedForGood = result.filter { (permission, granted) ->
            !granted && permission in WARNED_PERMISSIONS && !shouldShowRequestPermissionRationale(permission)
        }
        if (deniedForGood.isNotEmpty()) openAppInfo()
    }

    private val cameraRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanCode() else pairingSvc.reject(PairingProblem.NO_CAMERA)
    }

    private val scanRequest = registerForActivityResult(ScanContract()) { result ->
        result.contents?.let { pairingSvc.start(it) } // null - uzytkownik wrocil bez skanowania
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.textLogin.text = serverSvc.settings.username
        binding.textPassword.setOnClickListener { copy(binding.textPassword) }
        binding.textAddress.setOnClickListener { copy(binding.textAddress) }

        binding.switchAutostart.isChecked = generalSettings.autostart
        binding.switchAutostart.setOnCheckedChangeListener { _, checked -> generalSettings.autostart = checked }

        binding.buttonPermissions.setOnClickListener { requestMissingPermissions() }
        binding.buttonPair.setOnClickListener { pairWithPlmed() }
        binding.buttonStart.setOnClickListener {
            if (WebService.running.value) {
                serverSvc.stop(this)
            } else {
                serverSvc.start(this)
                if (missing(WARNED_PERMISSIONS).isNotEmpty()) requestMissingPermissions()
            }
            handler.postDelayed({ refreshState() }, 300)
        }
    }

    override fun onStart() {
        super.onStart()
        uiScope = MainScope().also { scope ->
            scope.launch { serverSvc.settings.password.collect { binding.textPassword.text = it } }
            scope.launch { pairingSvc.state.collect { showPairing(it) } }
        }
    }

    override fun onStop() {
        super.onStop()
        uiScope?.cancel()
        uiScope = null
        if (!isChangingConfigurations) pairingSvc.clearOutcome()
    }

    override fun onResume() {
        super.onResume()
        serverSvc.restoreIfWanted(this)
        refreshPermissions()
        refreshAddress()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    private fun pairWithPlmed() {
        when {
            !packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) -> pairingSvc.reject(PairingProblem.NO_CAMERA)
            missing(listOf(Manifest.permission.CAMERA)).isEmpty() -> scanCode()
            else -> cameraRequest.launch(Manifest.permission.CAMERA)
        }
    }

    private fun scanCode() {
        scanRequest.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt(getString(R.string.pair_scan_prompt))
                .setBeepEnabled(false)
                .setOrientationLocked(false)
        )
    }

    private fun showPairing(state: PairingState) {
        val working = state as? PairingState.Working
        binding.buttonPair.isEnabled = working == null
        binding.buttonPair.alpha = if (working == null) 1f else 0.5f
        binding.layoutPairStep.isVisible = working != null
        if (working != null) binding.textPairStep.text = stepText(working)

        val outcome = (state as? PairingState.Finished)?.outcome
        binding.textPairResult.isVisible = outcome != null
        if (outcome != null) {
            val paired = outcome is PairingOutcome.Paired
            binding.textPairResult.text = outcomeText(outcome)
            binding.textPairResult.setTextColor(ContextCompat.getColor(this, if (paired) R.color.plmed_ok else R.color.red_800))
        }

        val last = pairingSvc.last
        binding.textPairLast.isVisible = last != null
        if (last != null) {
            val time = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(last.at))
            binding.textPairLast.text = if (last.clinic.isEmpty()) {
                getString(R.string.pair_last_no_clinic, time)
            } else {
                getString(R.string.pair_last, last.clinic, time)
            }
        }

        if (pairingSvc.takePermissionsDue()) {
            binding.switchAutostart.isChecked = generalSettings.autostart
            if (missing(WARNED_PERMISSIONS).isNotEmpty()) requestMissingPermissions()
        }
    }

    private fun stepText(working: PairingState.Working): String = when (working.step) {
        PairingStep.FETCH -> getString(R.string.pair_step_fetch)
        PairingStep.APPLY -> getString(R.string.pair_step_apply)
        PairingStep.SEND -> getString(R.string.pair_step_send)
        PairingStep.WAIT -> getString(R.string.pair_step_wait, working.secondsLeft)
    }

    private fun outcomeText(outcome: PairingOutcome): String = when (outcome) {
        is PairingOutcome.Paired ->
            if (outcome.clinic.isEmpty()) getString(R.string.pair_ok_no_clinic) else getString(R.string.pair_ok, outcome.clinic)

        is PairingOutcome.Failed -> outcome.detail ?: getString(
            when (outcome.problem) {
                PairingProblem.NOT_PLMED_CODE -> R.string.pair_err_not_plmed
                PairingProblem.SMS_GATEWAY_CODE -> R.string.pair_err_sms_gateway
                PairingProblem.NO_CAMERA -> R.string.pair_err_no_camera
                PairingProblem.CODE_INVALID -> R.string.pair_err_code_invalid
                PairingProblem.RATE_LIMITED -> R.string.pair_err_rate_limited
                PairingProblem.NETWORK -> R.string.pair_err_network
                PairingProblem.HOST_ERROR -> R.string.pair_err_host
                PairingProblem.BAD_SETTINGS -> R.string.pair_err_bad_settings
                PairingProblem.SERVICE_NOT_STARTED -> R.string.pair_err_service
                PairingProblem.NO_WIFI -> R.string.pair_err_no_wifi
                PairingProblem.NOT_CONFIRMED -> R.string.pair_err_not_confirmed
                PairingProblem.REFUSED -> R.string.pair_err_refused
            }
        )
    }

    private fun refreshState() {
        val running = WebService.running.value
        binding.textState.setText(if (running) R.string.state_running else R.string.state_stopped)
        binding.textState.setTextColor(ContextCompat.getColor(this, if (running) R.color.plmed_ok else R.color.red_800))
        binding.buttonStart.setText(if (running) R.string.button_stop else R.string.button_start)
        binding.buttonStart.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (running) R.color.grey_700 else R.color.plmed_blue)
        )

        val contact = WebService.lastContact.value
        binding.textContact.text = if (contact == null) {
            getString(R.string.contact_never)
        } else {
            getString(R.string.contact_ago, ago(System.currentTimeMillis() - contact))
        }
    }

    private fun ago(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return when {
            s < 60 -> getString(R.string.ago_seconds, s.toInt())
            s < 3600 -> getString(R.string.ago_minutes, (s / 60).toInt())
            s < 86400 -> getString(R.string.ago_hours, (s / 3600).toInt())
            s < 2 * 86400 -> getString(R.string.ago_one_day)
            else -> getString(R.string.ago_days, (s / 86400).toInt())
        }
    }

    private fun refreshAddress() {
        val port = serverSvc.settings.port
        thread(name = "PlmedTelefon-ip") {
            val ip = connectionSvc.getLocalIP()
            runOnUiThread {
                if (!isDestroyed) binding.textAddress.text = if (ip != null) "$ip:$port" else getString(R.string.no_wifi)
            }
        }
    }

    private fun refreshPermissions() {
        val phone = missing(PHONE_PERMISSIONS).isNotEmpty()
        val callLog = missing(CALL_LOG_PERMISSIONS).isNotEmpty()
        val what = when {
            phone && callLog -> getString(
                R.string.permissions_both, getString(R.string.permission_phone), getString(R.string.permission_call_log)
            )

            phone -> getString(R.string.permission_phone)
            callLog -> getString(R.string.permission_call_log)
            else -> null
        }
        binding.layoutPermissions.isVisible = what != null
        if (what != null) binding.textPermissions.text = getString(R.string.permissions_missing, what)
    }

    private fun requestMissingPermissions() {
        val toAsk = missing(WARNED_PERMISSIONS) +
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                missing(listOf(Manifest.permission.POST_NOTIFICATIONS))
            } else {
                emptyList()
            }
        if (toAsk.isEmpty()) return
        permissionsRequest.launch(toAsk.toTypedArray())
    }

    private fun openAppInfo() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } catch (e: ActivityNotFoundException) {
            // brak ekranu informacji o aplikacji - zostaje ostrzezenie
        }
    }

    private fun missing(permissions: List<String>) =
        permissions.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }

    private fun copy(view: TextView) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), view.text))
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val TICK_MS = 1_000L

        /** "Telefon": dzwonienie i stan rozmowy. */
        private val PHONE_PERMISSIONS = listOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)

        /** "Rejestr polaczen": numer dzwoniacego w rozgloszeniu i czas rozmowy. */
        private val CALL_LOG_PERMISSIONS = listOf(Manifest.permission.READ_CALL_LOG)

        private val WARNED_PERMISSIONS = PHONE_PERMISSIONS + CALL_LOG_PERMISSIONS
    }
}
