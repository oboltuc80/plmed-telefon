package pl.plmed.telefon.modules.server

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.gson.gson
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.netty.NettyApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.netty.channel.Channel
import io.netty.channel.ChannelFutureListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import pl.plmed.telefon.modules.calls.CallEvent
import pl.plmed.telefon.modules.calls.CallLogItem
import pl.plmed.telefon.modules.calls.EventStore
import pl.plmed.telefon.modules.calls.EventType
import pl.plmed.telefon.modules.calls.EventsPage
import pl.plmed.telefon.modules.calls.PhoneNumbers
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Base64

/** Wynik zlecenia dzwonienia (kontrakt par. 4). */
sealed interface PlaceCallResult {
    data class Started(val callId: Long) : PlaceCallResult
    data object NoPermission : PlaceCallResult
    data object Busy : PlaceCallResult
    data object NotStarted : PlaceCallResult
}

/** Brak uprawnienia do rejestru polaczen (GET /calls/log -> 403). */
class NoCallLogPermissionException : RuntimeException()

/** Strona Androida dla API - w testach jednostkowych zastepowana atrapa. */
interface TelefonBackend {
    val username: String

    /** Haslo obowiazujace teraz; zmiana (parowanie) dziala od razu, takze dla trwajacych zapytan `/events`. */
    val password: StateFlow<String>

    /** Udane logowanie - "Ostatni kontakt z PL-Med" na ekranie. */
    fun onAuthorized()

    /** GET /status bez `api`, `time` i `lastEventId` (dopisuje API). */
    fun status(): Map<String, Any?>

    val events: EventStore

    /** [number] juz sprawdzony ([PhoneNumbers.normalizeForDialing]). */
    suspend fun placeCall(number: String, requestId: String?): PlaceCallResult

    /** Rosnaco. Bez [sinceMs] - [limit] ostatnich. Brak uprawnienia -> [NoCallLogPermissionException]. */
    fun callLog(sinceMs: Long?, limit: Int): List<CallLogItem>
}

/**
 * PL-Med T1: API PL-Med Telefon - kontrakt `KONTRAKT_PLMed_Telefon_API.md` 0.6 (par. 1-5). Bez zaleznosci od
 * Androida: ten sam modul uruchamia WebService (Netty na telefonie) i testy jednostkowe (Netty na JVM).
 * Numery nie trafiaja do logow: brak CallLogging, bledy bez tresci zapytania.
 */
fun Application.telefonApi(backend: TelefonBackend, zone: ZoneId = ZoneId.systemDefault()) {
    val api = TelefonApi(backend, zone)

    install(ContentNegotiation) {
        gson {
            serializeNulls()
            disableHtmlEscaping()
        }
    }
    install(StatusPages) {
        exception<Throwable> { call, cause ->
            when (cause) {
                is BadRequestException -> call.respond(
                    HttpStatusCode.BadRequest, apiError("bad_request", "Niepoprawne zapytanie")
                )

                else -> call.respond(
                    HttpStatusCode.InternalServerError, apiError("internal", "Błąd wewnętrzny aplikacji")
                )
            }
        }
        status(HttpStatusCode.NotFound) { call, status ->
            call.respond(status, apiError("not_found", "Nie ma takiego adresu"))
        }
        status(HttpStatusCode.MethodNotAllowed) { call, status ->
            call.respond(status, apiError("method_not_allowed", "Niedozwolona metoda dla tego adresu"))
        }
    }
    routing {
        route("/api/v1") {
            get("/status") { if (api.authorized(this)) api.status(this) }
            get("/events") { if (api.authorized(this)) api.events(this) }
            post("/calls") { if (api.authorized(this)) api.placeCall(this) }
            get("/calls/log") { if (api.authorized(this)) api.callLog(this) }
        }
    }
}

internal fun apiError(code: String, message: String): Map<String, Any?> = linkedMapOf("code" to code, "message" to message)

internal class TelefonApi(private val backend: TelefonBackend, zone: ZoneId) {
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx").withZone(zone)
    private val zoneId = zone

    fun iso(ms: Long): String = timeFormat.format(Instant.ofEpochMilli(ms))

    suspend fun authorized(ctx: RoutingContext): Boolean {
        if (loginOk(ctx)) {
            backend.onAuthorized()
            return true
        }
        unauthorized(ctx)
        return false
    }

    private fun loginOk(ctx: RoutingContext, password: String = backend.password.value): Boolean {
        val header = ctx.call.request.headers[HttpHeaders.Authorization] ?: return false
        return checkBasic(header, backend.username, password)
    }

    private suspend fun unauthorized(ctx: RoutingContext) {
        ctx.call.response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"PL-Med Telefon\", charset=\"UTF-8\"")
        ctx.call.respond(HttpStatusCode.Unauthorized, apiError("unauthorized", "Brak logowania albo błędny login lub hasło"))
    }

    suspend fun status(ctx: RoutingContext) {
        val body = LinkedHashMap(backend.status())
        body["api"] = CONTRACT_VERSION
        body["time"] = iso(System.currentTimeMillis()) // zegar telefonu w chwili odpowiedzi (kontrakt 0.6)
        body["lastEventId"] = backend.events.cursorNow()
        ctx.call.respond(HttpStatusCode.OK, body)
    }

    suspend fun events(ctx: RoutingContext) {
        val params = ctx.call.request.queryParameters
        val afterText = params["after"]
        val after = when {
            afterText.isNullOrEmpty() -> null
            else -> afterText.toLongOrNull() ?: return badRequest(ctx, "Parametr after musi być liczbą")
        }
        val waitText = params["wait"]
        val wait = when {
            waitText.isNullOrEmpty() -> 0
            else -> (waitText.toIntOrNull() ?: return badRequest(ctx, "Parametr wait musi być liczbą 0..25"))
                .coerceIn(0, MAX_WAIT_SEC)
        }
        if (after == null) {
            // start "od teraz": pusta lista i lastEventId
            ctx.call.respond(HttpStatusCode.OK, page(backend.events.cursorNow(), emptyList()))
            return
        }
        val channel = (ctx.call.pipelineCall.engineCall as? NettyApplicationCall)?.context?.channel()
        val page = untilDisconnect(channel) { awaitEvents(ctx, after, wait * 1000L) }
            ?: return // klient sie rozlaczyl - nie ma komu odpowiadac
        if (!loginOk(ctx)) return unauthorized(ctx) // haslo zmienilo sie w trakcie oczekiwania
        ctx.call.respond(HttpStatusCode.OK, page(page.lastEventId, page.events))
    }

    /** Czeka na zdarzenie; zmiana hasla konczy oczekiwanie od razu (o odpowiedzi 401 decyduje [events]). */
    private suspend fun awaitEvents(ctx: RoutingContext, after: Long, waitMs: Long): EventsPage = coroutineScope {
        val page = async { backend.events.await(after, waitMs) }
        val revoked = launch { backend.password.first { !loginOk(ctx, it) } }
        select<EventsPage> {
            revoked.onJoin { backend.events.pageAfter(after) }
            page.onAwait { it }
        }.also { coroutineContext.cancelChildren() }
    }

    /**
     * Ktor 3.0.3 (Netty) nie przerywa obslugi zapytania, gdy klient zamknie polaczenie (NettyHttp1Handler.
     * channelInactive nie anuluje wywolania) - oczekiwanie wisialoby do konca `wait`. Zamkniecie kanalu anuluje
     * [block]; wynik null = klient odlaczony.
     */
    private suspend fun <T> untilDisconnect(channel: Channel?, block: suspend () -> T): T? {
        if (channel == null) return block()
        if (!channel.isActive) return null
        return coroutineScope {
            val job = async { block() }
            val listener = ChannelFutureListener { job.cancel() }
            channel.closeFuture().addListener(listener)
            try {
                job.await()
            } catch (e: CancellationException) {
                if (job.isCancelled && !channel.isActive) null else throw e
            } finally {
                channel.closeFuture().removeListener(listener)
            }
        }
    }

    suspend fun placeCall(ctx: RoutingContext) {
        val root: JsonObject = try {
            val element = JsonParser.parseString(ctx.call.receiveText())
            if (!element.isJsonObject) return badRequest(ctx, "Oczekiwany obiekt JSON")
            element.asJsonObject
        } catch (e: JsonParseException) {
            return badRequest(ctx, "Niepoprawny JSON")
        }

        val numberEl = root.get("number")
        val raw = if (numberEl != null && numberEl.isJsonPrimitive) numberEl.asString else null
        val number = PhoneNumbers.normalizeForDialing(raw)
            ?: return ctx.call.respond(HttpStatusCode.BadRequest, apiError("bad_number", "Numer niedozwolony"))

        val requestEl = root.get("requestId")
        val requestId = when {
            requestEl == null || requestEl.isJsonNull -> null
            requestEl.isJsonPrimitive -> requestEl.asString
            else -> return badRequest(ctx, "requestId musi być tekstem")
        }
        if (requestId != null && requestId.length > MAX_REQUEST_ID) {
            return badRequest(ctx, "requestId najwyżej $MAX_REQUEST_ID znaków")
        }

        when (val result = backend.placeCall(number, requestId)) {
            is PlaceCallResult.Started -> ctx.call.respond(
                HttpStatusCode.OK, linkedMapOf("started" to true, "callId" to result.callId)
            )

            PlaceCallResult.NoPermission -> ctx.call.respond(
                HttpStatusCode.Forbidden, apiError("no_permission", "Brak uprawnienia „Telefon”")
            )

            PlaceCallResult.Busy -> ctx.call.respond(
                HttpStatusCode.Conflict, apiError("busy", "Telefon w trakcie rozmowy albo poprzednie zlecenie sprzed < 5 s")
            )

            PlaceCallResult.NotStarted -> ctx.call.respond(
                HttpStatusCode.GatewayTimeout, apiError("not_started", "Zlecone, ale telefon nie zaczął wybierać")
            )
        }
    }

    suspend fun callLog(ctx: RoutingContext) {
        val params = ctx.call.request.queryParameters
        val sinceText = params["since"]
        val since = when {
            sinceText.isNullOrEmpty() -> null
            else -> parseIso(sinceText) ?: return badRequest(ctx, "Parametr since musi być czasem ISO 8601")
        }
        val limitText = params["limit"]
        val limit = when {
            limitText.isNullOrEmpty() -> DEFAULT_LOG_LIMIT
            else -> (limitText.toIntOrNull() ?: return badRequest(ctx, "Parametr limit musi być liczbą 1..500"))
                .coerceIn(1, MAX_LOG_LIMIT)
        }
        val items = try {
            backend.callLog(since, limit)
        } catch (e: NoCallLogPermissionException) {
            return ctx.call.respond(HttpStatusCode.Forbidden, apiError("no_permission", "Brak uprawnienia „Rejestr połączeń”"))
        } catch (e: SecurityException) {
            return ctx.call.respond(HttpStatusCode.Forbidden, apiError("no_permission", "Brak uprawnienia „Rejestr połączeń”"))
        }
        ctx.call.respond(HttpStatusCode.OK, linkedMapOf("calls" to items.map { logItem(it) }))
    }

    /** ISO 8601: z przesunieciem strefy albo 'Z'; bez strefy - czas telefonu. Niezakodowany '+' przychodzi jako spacja. */
    fun parseIso(text: String): Long? {
        val candidates = if (text.contains(' ')) listOf(text, text.replace(' ', '+')) else listOf(text)
        for (s in candidates) {
            try {
                return OffsetDateTime.parse(s).toInstant().toEpochMilli()
            } catch (e: DateTimeParseException) {
            }
            try {
                return LocalDateTime.parse(s).atZone(zoneId).toInstant().toEpochMilli()
            } catch (e: DateTimeParseException) {
            }
        }
        return null
    }

    private fun page(lastEventId: Long, events: List<CallEvent>): Map<String, Any?> =
        linkedMapOf("lastEventId" to lastEventId, "events" to events.map { event(it) })

    fun event(e: CallEvent): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>(
            "id" to e.id,
            "callId" to e.call.callId,
            "type" to e.type.json,
            "direction" to e.call.direction.json,
            "number" to e.call.number,
            "numberHidden" to e.call.numberHidden,
            "time" to iso(e.time),
        )
        if (e.type == EventType.DIALING && e.requestId != null) m["requestId"] = e.requestId
        if (e.type == EventType.ENDED) {
            m["connected"] = e.connected
            m["durationSec"] = e.durationSec
            m["source"] = e.source?.json
            m["logId"] = e.logId // zawsze w `ended`: null przy source=state
        }
        if (e.type == EventType.ANSWERED || e.type == EventType.ENDED) m["startTime"] = e.startTime?.let { iso(it) }
        return m
    }

    private fun logItem(i: CallLogItem): Map<String, Any?> = linkedMapOf(
        "logId" to i.logId,
        "direction" to i.direction.json,
        "result" to i.result,
        "number" to i.number,
        "numberHidden" to i.numberHidden,
        "time" to iso(i.time),
        "durationSec" to i.durationSec,
    )

    private suspend fun badRequest(ctx: RoutingContext, message: String) {
        ctx.call.respond(HttpStatusCode.BadRequest, apiError("bad_request", message))
    }

    companion object {
        /** Wersja kontraktu w `/status` - PL-Med rozpoznaje po niej, co aplikacja umie. */
        const val CONTRACT_VERSION = "0.6"
        const val MAX_WAIT_SEC = 25
        const val MAX_REQUEST_ID = 40
        const val DEFAULT_LOG_LIMIT = 100
        const val MAX_LOG_LIMIT = 500

        /** HTTP Basic, porownanie w stalym czasie. */
        fun checkBasic(header: String, user: String, password: String): Boolean {
            if (!header.regionMatches(0, "Basic ", 0, 6, ignoreCase = true)) return false
            val decoded = try {
                String(Base64.getDecoder().decode(header.substring(6).trim()), StandardCharsets.UTF_8)
            } catch (e: IllegalArgumentException) {
                return false
            }
            val i = decoded.indexOf(':')
            if (i < 0) return false
            val userOk = MessageDigest.isEqual(decoded.substring(0, i).toByteArray(), user.toByteArray())
            val passOk = MessageDigest.isEqual(decoded.substring(i + 1).toByteArray(), password.toByteArray())
            return userOk and passOk
        }
    }
}
