package pl.plmed.telefon.modules.pairing

import org.koin.dsl.module
import pl.plmed.telefon.modules.settings.PreferencesStorage

val pairingModule = module {
    single { PairingService(get(), get(), get(), get(), PreferencesStorage(get(), "pairing")) }
}
