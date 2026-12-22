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
import org.koin.android.ext.android.inject
import pl.plmed.telefon.databinding.ActivityMainBinding
import pl.plmed.telefon.modules.connection.ConnectionService
import pl.plmed.telefon.modules.server.ServerService
import pl.plmed.telefon.modules.server.WebService
import pl.plmed.telefon.modules.settings.GeneralSettings
import kotlin.concurrent.thread

/**
 * PL-Med T1: jedyny ekran - logotyp, stan uslugi, ostatni kontakt z PL-Med, adres / login / haslo, ostrzezenie
 * o uprawnieniach (jak W16 w Bramce SMS: sprawdzane przy kazdym powrocie na ekran), autostart, Uruchom / Zatrzymaj.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    private val serverSvc: ServerService by inject()
    private val generalSettings: GeneralSettings by inject()
    private val connectionSvc: ConnectionService by inject()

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.textLogin.text = serverSvc.settings.username
        binding.textPassword.text = serverSvc.settings.password
        binding.textPassword.setOnClickListener { copy(binding.textPassword) }
        binding.textAddress.setOnClickListener { copy(binding.textAddress) }

        binding.switchAutostart.isChecked = generalSettings.autostart
        binding.switchAutostart.setOnCheckedChangeListener { _, checked -> generalSettings.autostart = checked }

        binding.buttonPermissions.setOnClickListener { requestMissingPermissions() }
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
