package pl.plmed.telefon.modules.connection

import android.content.Context
import pl.plmed.telefon.modules.connection.ip.LocalIPProvider
import pl.plmed.telefon.modules.connection.ip.PublicIPProvider

class ConnectionService(
    context: Context
) {
    private val localIPProvider = LocalIPProvider(context)
    private val publicIPProvider = PublicIPProvider()

    suspend fun getLocalIP(): String? = localIPProvider.getIP()
    suspend fun getPublicIP(): String? = publicIPProvider.getIP()
}