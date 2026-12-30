package pl.plmed.telefon.modules.pairing

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.IOException

/** Dlaczego parowanie sie nie udalo - zdania dla uzytkownika sa w strings.xml. */
enum class PairingProblem {
    NOT_PLMED_CODE,
    SMS_GATEWAY_CODE,
    NO_CAMERA,
    CODE_INVALID,
    RATE_LIMITED,
    NETWORK,
    HOST_ERROR,
    BAD_SETTINGS,
    SERVICE_NOT_STARTED,
    NO_WIFI,
    NOT_CONFIRMED,
    REFUSED,
}

/** [detail] - zdanie z hosta albo z PL-Med, gdy je podal. */
internal class PairingException(val problem: PairingProblem, val detail: String? = null) : Exception()

/** Dane telefonu dla PL-Med (kontrakt par. 8, krok 3). */
class PhoneData(
    val ip: String,
    val port: Int,
    val username: String,
    val deviceId: String,
    val model: String,
    val appVersion: String,
)

/** Trzy zapytania telefonu do hosta (KONTRAKT_Bramka_SMS_parowanie.md, "Wywolania telefonu"). */
internal class PairingHost(private val transport: HostTransport) {
    class Settings(val clinic: String, val password: String, val port: Int?)

    class Result(val ok: Boolean, val message: String?)

    /** [phoneReceived] - host ma juz dane telefonu; [result] - odpowiedz PL-Med, null dopoki jej nie ma. */
    class State(val phoneReceived: Boolean, val result: Result?)

    fun settings(code: ScannedCode.Telefon): Settings {
        val json = call("GET", url(code))
        val settings = json.obj("settings")
        return Settings(
            clinic = json.text("clinic")?.trim().orEmpty(),
            password = settings?.text("password").orEmpty(),
            port = settings?.text("port")?.toIntOrNull(),
        )
    }

    fun sendPhone(code: ScannedCode.Telefon, phone: PhoneData) {
        val body = JsonObject().apply {
            addProperty("ip", phone.ip)
            addProperty("port", phone.port)
            addProperty("username", phone.username)
            addProperty("device_id", phone.deviceId)
            addProperty("model", phone.model)
            addProperty("app_version", phone.appVersion)
        }
        call("POST", url(code) + "/phone", body)
    }

    /** Uwaga: odpowiedz ze stanem `done` kasuje wpis na hoscie, wiec jej wyniku nie wolno zgubic. */
    fun state(code: ScannedCode.Telefon): State {
        val json = call("GET", url(code) + "/result")
        return State(
            phoneReceived = json.text("state") in listOf("phone", "done"),
            result = json.obj("result")?.let { Result(it.isTrue("ok"), it.text("message")?.takeIf(String::isNotBlank)) },
        )
    }

    private fun url(code: ScannedCode.Telefon) = "${code.base}/pair/${code.code}"

    private fun call(method: String, url: String, body: JsonObject? = null): JsonObject {
        val reply = try {
            transport.call(method, url, body?.toString())
        } catch (e: IOException) {
            throw PairingException(PairingProblem.NETWORK)
        }
        val json = try {
            JsonParser.parseString(reply.body) as? JsonObject
        } catch (e: JsonParseException) {
            null
        }
        if (reply.code in 200..299 && json != null && json.isTrue("ok")) return json
        throw when (json?.text("error")) {
            "code_invalid", "not_found" -> PairingException(PairingProblem.CODE_INVALID)
            "rate_limited" -> PairingException(PairingProblem.RATE_LIMITED)
            else -> PairingException(PairingProblem.HOST_ERROR, json?.text("message"))
        }
    }

    private fun JsonObject.text(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.obj(name: String): JsonObject? = get(name) as? JsonObject

    private fun JsonObject.isTrue(name: String): Boolean = text(name) == "true"
}
