package pl.plmed.telefon.modules.connection

import android.content.Context
import pl.plmed.telefon.modules.connection.ip.LocalIPProvider

/** Adres w sieci lokalnej do pokazania na ekranie (bez zapytan do internetu - publiczny adres IP wyciety). */
class ConnectionService(
    context: Context
) {
    private val localIPProvider = LocalIPProvider(context)

    fun getLocalIP(): String? = localIPProvider.getIP()

    /** Tylko adres w sieci Wi-Fi - pod adresem danych komorkowych PL-Med telefonu nie znajdzie. */
    fun getWifiIP(): String? = localIPProvider.getWifiIP()
}
