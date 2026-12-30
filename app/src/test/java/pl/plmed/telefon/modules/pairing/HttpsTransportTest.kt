package pl.plmed.telefon.modules.pairing

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** PL-Med T1c: polaczenie z hostem na lokalnym serwerze (adresy https podmienione na 127.0.0.1). */
class HttpsTransportTest {
    private lateinit var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>
    private var port = 0
    private var redirected = false
    private val transport = HttpsTransport { url -> URL("http://127.0.0.1:$port${url.path}").openConnection() as HttpURLConnection }

    @Before
    fun start() {
        server = embeddedServer(Netty, port = 0, host = "127.0.0.1", watchPaths = emptyList()) {
            routing {
                get("/pair/QFVSAZ") { call.respondText("{\"ok\":true,\"clinic\":\"Zażółć\"}", ContentType.Application.Json) }
                get("/pair/ZLYKOD") {
                    call.respondText("{\"ok\":false,\"error\":\"code_invalid\"}", ContentType.Application.Json, HttpStatusCode.NotFound)
                }
                get("/pair/DALEJ2") { call.respondRedirect("/inny") }
                get("/inny") {
                    redirected = true
                    call.respondText("{\"ok\":true}")
                }
                post("/pair/QFVSAZ/phone") { call.respondText(call.request.header("Content-Type") + "|" + call.receiveText()) }
            }
        }.start(wait = false)
        port = runBlocking { server.engine.resolvedConnectors().first().port }
    }

    @After
    fun stop() {
        server.stop(0, 1_000)
    }

    @Test
    fun getAndPost() {
        val r = transport.call("GET", "$HUB/pair/QFVSAZ", null)
        assertEquals(200, r.code)
        assertEquals("{\"ok\":true,\"clinic\":\"Zażółć\"}", r.body)
        val sent = "{\"model\":\"Żółty telefon\"}"
        assertEquals("application/json; charset=utf-8|$sent", transport.call("POST", "$HUB/pair/QFVSAZ/phone", sent).body)
    }

    @Test
    fun errorReplyHasBody() {
        val r = transport.call("GET", "$HUB/pair/ZLYKOD", null)
        assertEquals(404, r.code)
        assertEquals("{\"ok\":false,\"error\":\"code_invalid\"}", r.body)
    }

    @Test
    fun redirectNotFollowed() {
        assertEquals(302, transport.call("GET", "$HUB/pair/DALEJ2", null).code)
        assertFalse(redirected)
    }

    @Test
    fun onlyHttps() {
        assertThrows(IOException::class.java) { transport.call("GET", "http://hub.pl-med.pl/pair/QFVSAZ", null) }
    }

    @Test
    fun noServerIsIOException() {
        val nobody = HttpsTransport { URL("http://127.0.0.1:1/").openConnection() as HttpURLConnection }
        assertThrows(IOException::class.java) { nobody.call("GET", "$HUB/pair/QFVSAZ", null) }
    }

    companion object {
        private const val HUB = "https://hub.pl-med.pl"
    }
}
