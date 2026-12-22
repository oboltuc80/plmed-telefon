package pl.plmed.telefon.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject
import pl.plmed.telefon.modules.server.ServerService
import pl.plmed.telefon.modules.settings.GeneralSettings

/**
 * Start telefonu: usluga rusza, gdy wlaczone "Uruchamiaj przy starcie telefonu" (targetSdk 34 - dataSync moze
 * startowac z BOOT_COMPLETED). PL-Med: takze po aktualizacji aplikacji (MY_PACKAGE_REPLACED), gdy usluga dzialala -
 * aktualizacja zatrzymuje proces, a nowa wersja do testu ma od razu odpowiadac.
 */
class BootReceiver : BroadcastReceiver(), KoinComponent {
    private val settings: GeneralSettings by inject()

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        when (action) {
            in bootEvents -> if (settings.autostart) get<ServerService>().start(context)
            Intent.ACTION_MY_PACKAGE_REPLACED -> if (settings.serviceWanted) get<ServerService>().start(context)
        }
    }

    companion object {
        private val bootEvents = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
        )
    }
}
