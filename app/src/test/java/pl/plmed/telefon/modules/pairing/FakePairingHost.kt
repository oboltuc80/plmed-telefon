package pl.plmed.telefon.modules.pairing

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException

/** Czas testu: przesuwa go tylko [PairingFlow] (pause) i sam test. */
internal class FakeClock {
    var now = 0L
}

/**
 * Atrapa hosta wg `KONTRAKT_Bramka_SMS_parowanie.md` i `api.php`: jeden wpis, stany new / taken / phone / done,
 * wygasniecie po 600 s, limit 30 nieudanych prob, wpis kasowany po oddaniu wyniku. Bez sieci.
 */
internal class FakePairingHost(private val clock: FakeClock) : HostTransport {
    enum class Fault {
        /** Zapytanie nie doszlo do hosta. */
        REQUEST_LOST,

        /** Host zrobil swoje, odpowiedz przepadla. */
        REPLY_LOST,

        /** 200 i strona HTML zamiast JSON (np. logowanie do Wi-Fi w hotelu). */
        HTML,

        /** 500 `storage` - host nie zapisal stanu. */
        STORAGE,
    }

    private class Entry(val clinic: String?, val settings: JsonObject, val expiresAt: Long) {
        var state = "new"
        var phone: JsonObject? = null
        var result: JsonObject? = null
    }

    private var entry: Entry? = null
    private var misses = 0

    /** Odpowiedz PL-Med: tyle ms po dostaniu danych telefonu. null - PL-Med milczy. */
    var plmedAnswer: Triple<Long, Boolean, String>? = Triple(3_000L, true, "PL-Med połączył się z telefonem")
    private var phoneAt = 0L

    /** Bledy kolejnych zapytan danego rodzaju: "GET", "POST phone", "GET result". */
    val faults = HashMap<String, ArrayDeque<Fault>>()
    val requests = ArrayList<String>()
    val phone: JsonObject? get() = received
    private var received: JsonObject? = null
    val exists: Boolean get() = entry != null

    fun newCode(clinic: String? = "Klinika Testowa", password: String? = "NoweHaslo234567", port: Int? = 8084) {
        val settings = JsonObject()
        if (password != null) settings.addProperty("password", password)
        if (port != null) settings.addProperty("port", port)
        entry = Entry(clinic, settings, clock.now + 600_000)
    }

    fun fault(kind: String, vararg list: Fault) {
        faults.getOrPut(kind) { ArrayDeque() }.addAll(list)
    }

    fun missMany(count: Int) {
        misses += count
    }

    /** PL-Med wycofal sie albo odpowiedzial, zanim telefon wyslal dane. */
    fun plmedAnswersNow(ok: Boolean, message: String) = answer(entry!!, ok, message)

    fun expire() {
        entry = null
    }

    override fun call(method: String, url: String, body: String?): HostReply {
        val rest = url.removePrefix("$BASE/pair/$CODE")
        check(rest != url) { "nieoczekiwany adres" }
        val kind = (method + rest.replace('/', ' '))
        requests += kind
        val fault = faults[kind]?.removeFirstOrNull()
        if (fault == Fault.REQUEST_LOST) throw IOException("brak sieci")
        if (fault == Fault.HTML) return HostReply(200, "<html><body>Zaloguj sie</body></html>")
        if (fault == Fault.STORAGE) return error(500, "storage", "Nie można zapisać stanu parowania")
        val reply = handle(kind, body)
        if (fault == Fault.REPLY_LOST) throw IOException("brak odpowiedzi")
        return reply
    }

    private fun handle(kind: String, body: String?): HostReply {
        if (misses >= 30) return error(429, "rate_limited", "Za dużo nieudanych prób")
        val e = entry?.takeIf { it.expiresAt >= clock.now }
        if (e == null) {
            entry = null
            misses++
            return error(404, "code_invalid", "Kod jest nieprawidłowy albo wygasł")
        }
        return when (kind) {
            "GET" -> {
                if (e.state == "new") e.state = "taken"
                ok {
                    addProperty("clinic", e.clinic)
                    add("settings", e.settings)
                    addProperty("expires_at", e.expiresAt / 1000)
                }
            }

            "POST phone" -> {
                received = JsonParser.parseString(body!!).asJsonObject
                e.phone = received
                e.state = "phone"
                phoneAt = clock.now
                ok { addProperty("state", "phone") }
            }

            "GET result" -> {
                plmedAnswer?.let { (after, ok, message) ->
                    if (e.state == "phone" && e.result == null && clock.now >= phoneAt + after) answer(e, ok, message)
                }
                val reply = ok {
                    addProperty("state", e.state)
                    add("result", e.result)
                }
                if (e.state == "done") entry = null
                reply
            }

            else -> error(404, "not_found", "Nieznana trasa")
        }
    }

    private fun answer(e: Entry, ok: Boolean, message: String) {
        e.result = JsonObject().apply {
            addProperty("ok", ok)
            addProperty("message", message)
            addProperty("at", clock.now / 1000)
        }
        e.state = "done"
    }

    private fun ok(fill: JsonObject.() -> Unit) = HostReply(200, JsonObject().apply { addProperty("ok", true) }.apply(fill).toString())

    private fun error(status: Int, code: String, message: String) =
        HostReply(status, "{\"ok\":false,\"error\":\"$code\",\"message\":\"$message\"}")

    companion object {
        const val BASE = "https://hub.pl-med.pl/bramka-sms"
        const val CODE = "QFVSAZ"
    }
}
