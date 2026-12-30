package pl.plmed.telefon.modules.settings

import android.content.Context
import org.koin.dsl.module
import pl.plmed.telefon.modules.server.ServerSettings

val settingsModule = module {
    factory { get<Context>().getSharedPreferences("plmed_telefon", Context.MODE_PRIVATE) }
    // jeden egzemplarz: haslo na czas parowania jest tylko w pamieci (ServerSettings.tryPassword)
    single { ServerSettings(PreferencesStorage(get(), "server")) }
    factory { GeneralSettings(PreferencesStorage(get(), "general")) }
}
