package pl.plmed.telefon.modules.server

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pl.plmed.telefon.modules.calls.CallEvent
import pl.plmed.telefon.modules.calls.CallInfo
import pl.plmed.telefon.modules.calls.CallLogItem
import pl.plmed.telefon.modules.calls.CallLogModel
import pl.plmed.telefon.modules.calls.CallLogRow
import pl.plmed.telefon.modules.calls.CallTracker
import pl.plmed.telefon.modules.calls.Direction
import pl.plmed.telefon.modules.calls.EndSource
import pl.plmed.telefon.modules.calls.EventStore
import pl.plmed.telefon.modules.calls.EventType
import pl.plmed.telefon.modules.calls.IdGenerator
import pl.plmed.telefon.modules.calls.MemIdStore
import pl.plmed.telefon.modules.calls.PhoneState
import pl.plmed.telefon.modules.calls.TrackerAction
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * PL-Med T1 (zlecenie par. 3): API na prawdziwym serwerze Netty (jak na telefonie), klient HTTP z JDK.
 * Numery testowe fikcyjne.
 */
class TelefonApiTest {
    private class FakeBackend : TelefonBackend {
        override val username = "plmed"
        override val password = MutableStateFlow("Ab3dEf7hJk9m")

        @Volatile
        var contacts = 0
        override fun onAuthorized() {
            contacts++
        }

        override fun status(): Map<String, Any?> = linkedMapOf("app" to "pl.plmed.telefon")

        override val events = EventStore(IdGenerator(MemIdStore()))

        @Volatile
        var placeResult: PlaceCallResult = PlaceCallResult.Started(123L)

        @Volatile
        var placed: Pair<String, String?>? = null
        override suspend fun placeCall(number: String, requestId: String?): PlaceCallResult {
            placed = number to requestId
            return placeResult
        }

        @Volatile
        var logSince: Long? = -1
        var log: () -> List<CallLogItem> = { emptyList() }
        override fun callLog(sinceMs: Long?, limit: Int): List<CallLogItem> {
            logSince = sinceMs
            return log().take(limit)
        }
    }

    private lateinit var backend: FakeBackend
    private lateinit var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
    private var port = 0
    private val pool = Executors.newCachedThreadPool()

    private val zone = ZoneId.of("Europe/Warsaw")

    @Before
    fun start() {
        backend = FakeBackend()
        server = embeddedServer(Netty, port = 0, host = "127.0.0.1", watchPaths = emptyList()) {
            telefonApi(backend, zone)
        }.start(wait = false)
        port = runBlocking { server.engine.resolvedConnectors().first().port }
    }

    @After
    fun stop() {
        pool.shutdownNow()
        server.stop(0, 1_000)
    }

    private class Response(val code: Int, val body: String, val headers: Map<String?, List<String>>) {
        val json: JsonObject get() = JsonParser.parseString(body).asJsonObject
    }

    private fun basic(user: String, pass: String) =
        "Basic " + Base64.getEncoder().encodeToString("$user:$pass".toByteArray(StandardCharsets.UTF_8))

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        auth: String? = basic("plmed", "Ab3dEf7hJk9m"),
    ): Response {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 2_000
        c.readTimeout = 30_000
        if (auth != null) c.setRequestProperty("Authorization", auth)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        }
        val code = c.responseCode
        val stream: InputStream? = if (code >= 400) c.errorStream else c.inputStream
        val text = stream?.use { String(it.readBytes(), StandardCharsets.UTF_8) } ?: ""
        return Response(code, text, c.headerFields)
    }

    private fun get(path: String, auth: String? = basic("plmed", "Ab3dEf7hJk9m")) = request("GET", path, auth = auth)

    private fun ringing(number: String?, hidden: Boolean = false): CallEvent = backend.events.add { id ->
        CallEvent(id, CallInfo(id - 1, Direction.IN, number, hidden), EventType.RINGING, System.currentTimeMillis())
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (condition()) return true
            Thread.sleep(20)
        }
        return condition()
    }

    // --- logowanie -------------------------------------------------------------------------------------------

    @Test
    fun noAuthorizationHeader401() {
        val r = get("/api/v1/status", auth = null)
        assertEquals(401, r.code)
        assertEquals("unauthorized", r.json["code"].asString)
        assertTrue(r.headers["WWW-Authenticate"]!!.single().startsWith("Basic "))
        assertEquals(0, backend.contacts)
    }

    @Test
    fun wrongLogin401() {
        assertEquals(401, get("/api/v1/status", auth = basic("plmed", "zle-haslo")).code)
        assertEquals(401, get("/api/v1/status", auth = basic("call", "Ab3dEf7hJk9m")).code)
        assertEquals(401, get("/api/v1/events?after=1&wait=5", auth = basic("plmed", "x")).code)
        assertEquals(401, get("/api/v1/status", auth = "Basic !!!").code)
        assertEquals(401, request("POST", "/api/v1/calls", "{\"number\":\"600100200\"}", auth = null).code)
        assertNull(backend.placed)
        assertEquals(0, backend.contacts)
    }

    /** Parowanie (kontrakt par. 8): haslo zmienia sie w dzialajacej usludze, cofniecie dziala tak samo. */
    @Test
    fun passwordChangeWorksAtOnce() {
        val old = backend.password.value
        assertEquals(200, get("/api/v1/status").code)
        backend.password.value = "NoweHaslo234567"
        assertEquals(401, get("/api/v1/status").code)
        assertEquals(200, get("/api/v1/status", auth = basic("plmed", "NoweHaslo234567")).code)
        backend.password.value = old
        assertEquals(200, get("/api/v1/status").code)
        assertEquals(401, get("/api/v1/status", auth = basic("plmed", "NoweHaslo234567")).code)
    }

    @Test
    fun passwordChangeEndsWaitingEventsWith401() {
        val cursor = backend.events.cursorNow()
        val waiting = pool.submit(Callable { get("/api/v1/events?after=$cursor&wait=20") })
        assertTrue(waitUntil(3_000) { backend.events.activeWaiters == 1 })
        val changed = System.currentTimeMillis()
        backend.password.value = "NoweHaslo234567"
        val r = waiting.get(5, TimeUnit.SECONDS)
        val elapsed = System.currentTimeMillis() - changed
        assertEquals(401, r.code)
        assertEquals("unauthorized", r.json["code"].asString)
        assertTrue("czas $elapsed ms", elapsed < 3_000)
        assertTrue(waitUntil(3_000) { backend.events.activeWaiters == 0 })

        // z nowym haslem oczekiwanie dziala jak dotad
        val again = pool.submit(Callable {
            get("/api/v1/events?after=$cursor&wait=20", auth = basic("plmed", "NoweHaslo234567"))
        })
        assertTrue(waitUntil(3_000) { backend.events.activeWaiters == 1 })
        val e = ringing("600100200")
        assertEquals(listOf(e.id), again.get(5, TimeUnit.SECONDS).json["events"].asJsonArray.map { it.asJsonObject["id"].asLong })
    }

    @Test
    fun statusHasContractVersion() {
        assertEquals("0.6", get("/api/v1/status").json["api"].asString)
    }

    @Test
    fun statusWithLastEventId() {
        val e = ringing("600100200")
        val r = get("/api/v1/status")
        assertEquals(200, r.code)
        assertEquals("pl.plmed.telefon", r.json["app"].asString)
        assertTrue(r.json["lastEventId"].asLong >= e.id)
        assertEquals(1, backend.contacts)
        assertTrue(r.headers["Content-Type"]!!.single().contains("application/json"))
    }

    // --- /events ------------------------------------------------------------------------------------------------

    @Test
    fun eventsWithoutAfterStartFromNow() {
        ringing("600100200")
        val r = get("/api/v1/events?wait=25")
        assertEquals(200, r.code)
        assertEquals(0, r.json["events"].asJsonArray.size())
        val cursor = r.json["lastEventId"].asLong
        val e = ringing("700100200")
        val r2 = get("/api/v1/events?after=$cursor")
        assertEquals(listOf(e.id), r2.json["events"].asJsonArray.map { it.asJsonObject["id"].asLong })
        assertEquals(e.id, r2.json["lastEventId"].asLong)
    }

    @Test
    fun eventDuringWaitReturnsImmediately() {
        val cursor = backend.events.cursorNow()
        val started = System.currentTimeMillis()
        val f = pool.submit(Callable { get("/api/v1/events?after=$cursor&wait=20") })
        assertTrue(waitUntil(3_000) { backend.events.activeWaiters == 1 })
        val e = ringing("+48600100200")
        val r = f.get(5, TimeUnit.SECONDS)
        val elapsed = System.currentTimeMillis() - started
        assertEquals(200, r.code)
        assertTrue("czas $elapsed ms", elapsed < 3_000)
        val ev = r.json["events"].asJsonArray.single().asJsonObject
        assertEquals(e.id, ev["id"].asLong)
        assertEquals("ringing", ev["type"].asString)
        assertEquals("in", ev["direction"].asString)
        assertEquals("+48600100200", ev["number"].asString)
        assertFalse(ev["numberHidden"].asBoolean)
        assertTrue(ev["time"].asString, ISO.matches(ev["time"].asString))
        assertFalse(ev.has("requestId"))
        assertFalse(ev.has("connected"))
        assertEquals(0, backend.events.activeWaiters)
    }

    @Test
    fun noEventsEmptyListAfterWait() {
        val cursor = backend.events.cursorNow()
        val started = System.currentTimeMillis()
        val r = get("/api/v1/events?after=$cursor&wait=1")
        val elapsed = System.currentTimeMillis() - started
        assertEquals(200, r.code)
        assertEquals(0, r.json["events"].asJsonArray.size())
        assertEquals(cursor, r.json["lastEventId"].asLong)
        assertTrue("czas $elapsed ms", elapsed in 900..3_000)
        assertEquals(0, backend.events.activeWaiters)
    }

    @Test
    fun twoClientsAtOnce() {
        val cursor = backend.events.cursorNow()
        val a = pool.submit(Callable { get("/api/v1/events?after=$cursor&wait=20") })
        val b = pool.submit(Callable { get("/api/v1/events?after=$cursor&wait=20") })
        assertTrue(waitUntil(3_000) { backend.events.activeWaiters == 2 })
        val e = ringing("600100200")
        for (f in listOf(a, b)) {
            val r = f.get(5, TimeUnit.SECONDS)
            assertEquals(200, r.code)
            assertEquals(listOf(e.id), r.json["events"].asJsonArray.map { it.asJsonObject["id"].asLong })
        }
        assertEquals(0, backend.events.activeWaiters)
    }

    @Test
    fun disconnectedClientLeavesNoWaiting() {
        val cursor = backend.events.cursorNow()
        val auth = basic("plmed", "Ab3dEf7hJk9m")
        Socket("127.0.0.1", port).use { s ->
            s.getOutputStream().write(
                ("GET /api/v1/events?after=$cursor&wait=25 HTTP/1.1\r\nHost: 127.0.0.1\r\n" +
                    "Authorization: $auth\r\n\r\n").toByteArray(StandardCharsets.US_ASCII)
            )
            s.getOutputStream().flush()
            assertTrue(waitUntil(3_000) { backend.events.activeWaiters == 1 })
        }
        // klient zamknal polaczenie - oczekiwanie znika od razu, nie po 25 s
        assertTrue("oczekujacych: ${backend.events.activeWaiters}", waitUntil(3_000) { backend.events.activeWaiters == 0 })
        // serwer nadal odpowiada
        assertEquals(200, get("/api/v1/status").code)
    }

    @Test
    fun eventsBadParameters() {
        assertEquals("bad_request", get("/api/v1/events?after=abc").json["code"].asString)
        assertEquals(400, get("/api/v1/events?after=1&wait=x").code)
        // wait poza zakresem - przyciete, nie blad
        val cursor = backend.events.cursorNow()
        assertEquals(200, get("/api/v1/events?after=$cursor&wait=-5").code)
    }

    @Test
    fun hiddenDialingAndEndedFields() {
        val cursor = backend.events.cursorNow()
        backend.events.add { id ->
            CallEvent(id, CallInfo(10, Direction.IN, null, true), EventType.RINGING, System.currentTimeMillis())
        }
        backend.events.add { id ->
            CallEvent(id, CallInfo(11, Direction.OUT, "600100200", false), EventType.DIALING, System.currentTimeMillis(), requestId = "abc")
        }
        backend.events.add { id ->
            CallEvent(
                id, CallInfo(11, Direction.OUT, "600100200", false), EventType.ENDED, System.currentTimeMillis(),
                connected = null, durationSec = 12, source = EndSource.STATE,
            )
        }
        backend.events.add { id ->
            CallEvent(
                id, CallInfo(10, Direction.IN, null, true), EventType.ENDED, System.currentTimeMillis(),
                connected = false, durationSec = 0, source = EndSource.CALLLOG,
            )
        }
        val list = get("/api/v1/events?after=$cursor").json["events"].asJsonArray.map { it.asJsonObject }
        assertEquals(4, list.size)
        assertTrue(list[0].has("number"))
        assertTrue(list[0]["number"].isJsonNull)
        assertTrue(list[0]["numberHidden"].asBoolean)
        assertEquals("abc", list[1]["requestId"].asString)
        assertEquals(11L, list[1]["callId"].asLong)
        assertEquals("ended", list[2]["type"].asString)
        assertTrue(list[2]["connected"].isJsonNull)
        assertEquals(12L, list[2]["durationSec"].asLong)
        assertEquals("state", list[2]["source"].asString)
        assertFalse(list[3]["connected"].asBoolean)
        assertEquals("calllog", list[3]["source"].asString)
        // rosnaco
        assertEquals(list.map { it["id"].asLong }.sorted(), list.map { it["id"].asLong })
    }

    /** Kontrakt 0.4: `logId` z `ended` (calllog) i z `/calls/log` to ta sama wartosc; czas 0 bez rozmowy. */
    @Test
    fun endedLogIdSameAsInCallLog() {
        val t = 1_800_000_000_000L
        val row = CallLogRow(4321, CallLogModel.MISSED_TYPE, "600100200", CallLogModel.PRESENTATION_ALLOWED, t, 11)
        val finish = TrackerAction.Finish(
            CallInfo(10, Direction.IN, "600100200", false), t, t + 11_000, false, 0,
        )
        backend.log = { listOf(CallLogModel.item(row)) }
        val cursor = backend.events.cursorNow()
        backend.events.add { id -> CallLogModel.ended(id, finish, row) }

        val ended = get("/api/v1/events?after=$cursor").json["events"].asJsonArray.single().asJsonObject
        val logged = get("/api/v1/calls/log").json["calls"].asJsonArray.single().asJsonObject
        assertEquals("calllog", ended["source"].asString)
        assertEquals(4321L, ended["logId"].asLong)
        assertEquals(logged["logId"].asLong, ended["logId"].asLong)
        assertEquals(0L, ended["durationSec"].asLong)
        assertEquals(0L, logged["durationSec"].asLong)
        assertFalse(ended["connected"].asBoolean)
    }

    @Test
    fun logIdKeyOnlyInEnded() {
        val call = CallInfo(10, Direction.IN, "600100200", false)
        val cursor = backend.events.cursorNow()
        for (type in listOf(EventType.RINGING, EventType.ANSWERED, EventType.DIALING)) {
            backend.events.add { id -> CallEvent(id, call, type, System.currentTimeMillis()) }
        }
        backend.events.add { id ->
            CallLogModel.ended(id, TrackerAction.Finish(call, 0, System.currentTimeMillis(), true, 20), null)
        }
        val list = get("/api/v1/events?after=$cursor").json["events"].asJsonArray.map { it.asJsonObject }
        assertEquals(listOf("ringing", "answered", "dialing", "ended"), list.map { it["type"].asString })
        for (e in list.take(3)) assertFalse(e["type"].asString, e.has("logId"))
        assertEquals("state", list[3]["source"].asString)
        assertTrue(list[3].has("logId"))
        assertTrue(list[3]["logId"].isJsonNull)
    }

    /** Kontrakt 0.4: `startTime` w `answered` i `ended` to tekst `time` z `ringing` / `dialing` tej rozmowy. */
    @Test
    fun startTimeSameAsTimeOfFirstEvent() {
        val tracker = CallTracker(IdGenerator(MemIdStore()), PhoneState.IDLE)
        val t = 1_800_000_000_000L
        val cursor = backend.events.cursorNow()
        fun rx(state: PhoneState, at: Long, row: CallLogRow? = null) {
            for (a in tracker.onBroadcast(state, "600100200", true, true, t + at)) {
                when (a) {
                    is TrackerAction.Emit -> backend.events.add { id -> a.toEvent(id) }
                    is TrackerAction.Finish -> backend.events.add { id -> CallLogModel.ended(id, a, row) }
                    is TrackerAction.RequestStarted -> Unit
                }
            }
        }
        rx(PhoneState.RINGING, 123)
        rx(PhoneState.OFFHOOK, 3_456)
        // czas wpisu w rejestrze jest inny niz poczatek z automatu - liczy sie automat
        val inRow = CallLogRow(5, CallLogModel.INCOMING_TYPE, "600100200", CallLogModel.PRESENTATION_ALLOWED, t + 1_500, 20)
        rx(PhoneState.IDLE, 23_000, inRow)
        rx(PhoneState.OFFHOOK, 60_789)
        rx(PhoneState.IDLE, 90_000)

        val list = get("/api/v1/events?after=$cursor").json["events"].asJsonArray.map { it.asJsonObject }
        assertEquals(listOf("ringing", "answered", "ended", "dialing", "ended"), list.map { it["type"].asString })
        val (ringing, answered, endedIn, dialing, endedOut) = list
        assertFalse(ringing.has("startTime"))
        assertFalse(dialing.has("startTime"))
        assertTrue(answered["startTime"].asString, ISO.matches(answered["startTime"].asString))
        assertEquals(ringing["time"].asString, answered["startTime"].asString)
        assertEquals("calllog", endedIn["source"].asString)
        assertEquals(ringing["time"].asString, endedIn["startTime"].asString)
        assertEquals("state", endedOut["source"].asString)
        assertEquals(dialing["time"].asString, endedOut["startTime"].asString)
    }

    @Test
    fun statusTimeIsCurrentPhoneTime() {
        val before = System.currentTimeMillis()
        val text = get("/api/v1/status").json["time"].asString
        val after = System.currentTimeMillis()
        assertTrue(text, ISO.matches(text))
        val time = OffsetDateTime.parse(text).toInstant().toEpochMilli()
        assertTrue("czas $text", time in (before - 2_000)..(after + 2_000))
    }

    // --- POST /calls ----------------------------------------------------------------------------------------

    @Test
    fun placeCallStarted() {
        val r = request("POST", "/api/v1/calls", "{\"number\":\"600 100-200\",\"requestId\":\"r-1\"}")
        assertEquals(200, r.code)
        assertTrue(r.json["started"].asBoolean)
        assertEquals(123L, r.json["callId"].asLong)
        assertEquals("600100200" to "r-1", backend.placed)
    }

    @Test
    fun placeCallBadNumber() {
        for (n in listOf("*21*600100200#", "#31#600100200", "600100200,1", "tel:600", "", "12")) {
            val r = request("POST", "/api/v1/calls", "{\"number\":\"$n\"}")
            assertEquals(n, 400, r.code)
            assertEquals(n, "bad_number", r.json["code"].asString)
        }
        assertEquals("bad_number", request("POST", "/api/v1/calls", "{}").json["code"].asString)
        assertNull(backend.placed)
    }

    @Test
    fun placeCallBadRequest() {
        assertEquals("bad_request", request("POST", "/api/v1/calls", "nie json").json["code"].asString)
        val long = "x".repeat(41)
        assertEquals("bad_request", request("POST", "/api/v1/calls", "{\"number\":\"600100200\",\"requestId\":\"$long\"}").json["code"].asString)
        assertNull(backend.placed)
        assertEquals(200, request("POST", "/api/v1/calls", "{\"number\":\"600100200\",\"requestId\":\"${"x".repeat(40)}\"}").code)
    }

    @Test
    fun placeCallResultCodes() {
        backend.placeResult = PlaceCallResult.NoPermission
        assertEquals("no_permission", request("POST", "/api/v1/calls", "{\"number\":\"600100200\"}").also { assertEquals(403, it.code) }.json["code"].asString)
        backend.placeResult = PlaceCallResult.Busy
        assertEquals("busy", request("POST", "/api/v1/calls", "{\"number\":\"600100200\"}").also { assertEquals(409, it.code) }.json["code"].asString)
        backend.placeResult = PlaceCallResult.NotStarted
        val r = request("POST", "/api/v1/calls", "{\"number\":\"600100200\"}")
        assertEquals(504, r.code)
        assertEquals("not_started", r.json["code"].asString)
        assertNotNull(r.json["message"].asString)
    }

    // --- /calls/log ---------------------------------------------------------------------------------------------

    @Test
    fun callLog() {
        val t = 1_800_000_000_000L
        backend.log = {
            listOf(
                CallLogItem(1, Direction.IN, "answered", "600100200", false, t, 21),
                CallLogItem(2, Direction.IN, "missed", null, true, t + 60_000, 0),
            )
        }
        val r = get("/api/v1/calls/log?limit=10")
        assertEquals(200, r.code)
        assertNull(backend.logSince)
        val calls = r.json["calls"].asJsonArray.map { it.asJsonObject }
        assertEquals(listOf(1L, 2L), calls.map { it["logId"].asLong })
        assertEquals("answered", calls[0]["result"].asString)
        assertEquals(21L, calls[0]["durationSec"].asLong)
        assertTrue(calls[1]["number"].isJsonNull)
        assertTrue(calls[1]["numberHidden"].asBoolean)
        assertTrue(ISO.matches(calls[0]["time"].asString))
        assertEquals("2027-01-15T09:00:00.000+01:00", calls[0]["time"].asString)

        // since z przesunieciem strefy; '+' niezakodowany przychodzi jako spacja
        get("/api/v1/calls/log?since=2027-01-15T09:00:00.000+01:00")
        assertEquals(t, backend.logSince)
        get("/api/v1/calls/log?since=2027-01-15T08:00:00Z")
        assertEquals(t, backend.logSince)
        get("/api/v1/calls/log?since=2027-01-15T09:00:00")
        assertEquals(t, backend.logSince)
        assertEquals("bad_request", get("/api/v1/calls/log?since=wczoraj").json["code"].asString)
    }

    @Test
    fun callLogNoPermission403() {
        backend.log = { throw NoCallLogPermissionException() }
        val r = get("/api/v1/calls/log")
        assertEquals(403, r.code)
        assertEquals("no_permission", r.json["code"].asString)
    }

    @Test
    fun unknownPath404Json() {
        val r = get("/api/v1/nie-ma")
        assertEquals(404, r.code)
        assertEquals("not_found", r.json["code"].asString)
    }

    companion object {
        private val ISO = Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}[+-]\d\d:\d\d""")
    }
}
