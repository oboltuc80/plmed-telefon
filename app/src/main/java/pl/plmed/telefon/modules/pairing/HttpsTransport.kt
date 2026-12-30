package pl.plmed.telefon.modules.pairing

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class HostReply(val code: Int, val body: String)

/** Jedno zapytanie do hosta parowania; brak odpowiedzi -> IOException. W testach zastepowane atrapa. */
fun interface HostTransport {
    fun call(method: String, url: String, body: String?): HostReply
}

/** Tylko https. Przekierowania wylaczone: kod i haslo nie moga trafic pod inny adres niz ten z kodu QR. */
internal class HttpsTransport(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : HostTransport {
    override fun call(method: String, url: String, body: String?): HostReply {
        val target = URL(url)
        if (target.protocol != "https") throw IOException("https only")
        val c = open(target)
        try {
            c.requestMethod = method
            c.connectTimeout = CONNECT_TIMEOUT_MS
            c.readTimeout = READ_TIMEOUT_MS
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.setRequestProperty("Accept", "application/json")
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            return HostReply(code, stream?.use { String(it.readBytes(), Charsets.UTF_8) } ?: "")
        } finally {
            c.disconnect()
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 15_000
    }
}
