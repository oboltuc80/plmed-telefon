package pl.plmed.telefon.modules.settings

import androidx.preference.PreferenceManager
import pl.plmed.telefon.modules.server.ServerSettings
import pl.plmed.telefon.modules.webhooks.TemporaryStorage
import pl.plmed.telefon.modules.webhooks.WebhooksSettings
import org.koin.dsl.module

val settingsModule = module {
    factory { PreferenceManager.getDefaultSharedPreferences(get()) }
    factory {
        ServerSettings(
            PreferencesStorage(get(), "server")
        )
    }
    factory {
        GeneralSettings(
            PreferencesStorage(get(), "general")
        )
    }
    factory {
        WebhooksSettings(
            PreferencesStorage(get(), "webhooks")
        )
    }
    factory {
        TemporaryStorage(
            PreferencesStorage(get(), "webhooks")
        )
    }
}