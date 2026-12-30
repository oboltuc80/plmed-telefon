package pl.plmed.telefon.modules.server

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.os.Build
import android.util.Log
import pl.plmed.telefon.modules.settings.GeneralSettings
import java.util.Locale

class ServerService(
    val settings: ServerSettings,
    private val general: GeneralSettings,
) {
    /** Uruchom (ekran, start telefonu, aktualizacja): zapamietuje, ze usluga ma dzialac. */
    fun start(context: Context): Boolean {
        settings.deviceId = settings.deviceId ?: getDeviceId(context)
        general.serviceWanted = true
        return try {
            WebService.start(context)
            true
        } catch (e: Throwable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                // proces w tle (np. obudzony rozgloszeniem) - usluge uruchomi ekran albo start telefonu
                Log.w(TAG, "Foreground service start not allowed in background")
                false
            } else {
                throw e
            }
        }
    }

    fun stop(context: Context) {
        general.serviceWanted = false
        WebService.stop(context)
    }

    /** Proces wstal ponownie (ekran aplikacji): przywroc usluge, jesli ma dzialac, a nie dziala. */
    fun restoreIfWanted(context: Context) {
        if (general.serviceWanted && !WebService.running.value) start(context)
    }

    private fun getDeviceId(context: Context): String {
        val firstInstallTime = context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
        val deviceName = "${Build.MANUFACTURER}/${Build.PRODUCT}"

        return deviceName.hashCode().toULong().toString(16).padStart(16, '0') +
            firstInstallTime.toULong().toString(16).padStart(16, '0')
    }

    companion object {
        private const val TAG = "PlmedTelefon"
    }
}

/** Model telefonu dla PL-Med: ten sam tekst w `/status` i w danych parowania. */
internal fun phoneModel(): String {
    val maker = Build.MANUFACTURER.replaceFirstChar { it.titlecase(Locale.ROOT) }
    return if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL else "$maker ${Build.MODEL}"
}
