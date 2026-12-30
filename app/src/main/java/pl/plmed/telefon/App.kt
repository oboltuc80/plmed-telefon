package pl.plmed.telefon

import android.app.Application
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import pl.plmed.telefon.modules.calls.CallsService
import pl.plmed.telefon.modules.calls.callsModule
import pl.plmed.telefon.modules.connection.connectionModule
import pl.plmed.telefon.modules.notifications.notificationsModule
import pl.plmed.telefon.modules.pairing.pairingModule
import pl.plmed.telefon.modules.server.serverModule
import pl.plmed.telefon.modules.settings.settingsModule

class App : Application() {
    override fun onCreate() {
        super.onCreate()

        // PL-Med: bez androidLogger() - Koin nie loguje
        startKoin {
            androidContext(this@App)
            modules(
                settingsModule,
                notificationsModule,
                serverModule,
                callsModule,
                connectionModule,
                pairingModule,
            )
        }

        // automat stanow rozmowy startuje ze stanem telefonu z tej chwili (start w trakcie rozmowy - CallTracker)
        get<CallsService>()
    }
}
