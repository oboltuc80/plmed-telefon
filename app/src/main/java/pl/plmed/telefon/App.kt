package pl.plmed.telefon

import android.app.Application
import pl.plmed.telefon.modules.calls.callsModule
import pl.plmed.telefon.modules.connection.connectionModule
import pl.plmed.telefon.modules.db.dbModule
import pl.plmed.telefon.modules.notifications.notificationsModule
import pl.plmed.telefon.modules.orchestrator.OrchestratorService
import pl.plmed.telefon.modules.orchestrator.orchestratorModule
import pl.plmed.telefon.modules.server.serverService
import pl.plmed.telefon.modules.settings.settingsModule
import pl.plmed.telefon.modules.webhooks.webhooksModule
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.startKoin

class App : Application() {
    override fun onCreate() {
        super.onCreate()

        startKoin {
            androidLogger()
            androidContext(this@App)
            modules(
                settingsModule,
                dbModule,
                notificationsModule,
                serverService,
                callsModule,
                webhooksModule,
                connectionModule,
                orchestratorModule,
            )
        }

        get<OrchestratorService>().start(this, true)
    }
}