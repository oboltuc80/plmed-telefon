package pl.plmed.telefon.modules.server

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.koin.android.ext.android.inject
import pl.plmed.telefon.BuildConfig
import pl.plmed.telefon.modules.calls.CallLogItem
import pl.plmed.telefon.modules.calls.CallsService
import pl.plmed.telefon.modules.calls.EventStore
import pl.plmed.telefon.modules.notifications.NotificationsService
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread

/** PL-Med T1: usluga pierwszoplanowa (dataSync) z serwerem HTTP API na porcie 8084. */
class WebService : Service() {
    private val settings: ServerSettings by inject()
    private val calls: CallsService by inject()
    private val notificationsService: NotificationsService by inject()

    private val wakeLock: PowerManager.WakeLock by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PlmedTelefon:server")
    }
    private val wifiLock: WifiManager.WifiLock by lazy {
        @Suppress("DEPRECATION")
        (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PlmedTelefon:server")
    }

    private var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null

    override fun onCreate() {
        super.onCreate()
        val startedAt = System.currentTimeMillis()
        val backend = AndroidBackend(this, settings, calls, startedAt)
        server = try {
            embeddedServer(Netty, port = settings.port, host = "0.0.0.0", watchPaths = emptyList()) {
                telefonApi(backend)
            }.also { it.start(wait = false) }
        } catch (e: Exception) {
            Log.e(TAG, "Server start failed: ${e.javaClass.simpleName}")
            null
        }
        wakeLock.acquire()
        wifiLock.acquire()
        _running.value = server != null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notificationsService.makeServiceNotification(this, settings.port)
        ServiceCompat.startForeground(
            this,
            NotificationsService.NOTIFICATION_ID_LOCAL_SERVICE,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (server == null) {
            // port zajety albo inny blad startu serwera - bez sensu trzymac usluge
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onDestroy() {
        if (wifiLock.isHeld) wifiLock.release()
        if (wakeLock.isHeld) wakeLock.release()
        val s = server
        server = null
        if (s != null) thread(name = "PlmedTelefon-stop") { s.stop(500, 2_000) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        _running.value = false
        super.onDestroy()
    }

    /** Strona Androida dla [telefonApi]. */
    private class AndroidBackend(
        private val context: Context,
        private val settings: ServerSettings,
        private val calls: CallsService,
        private val startedAt: Long,
    ) : TelefonBackend {
        override val username: String = settings.username
        private val password = settings.password
        private val iso = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx").withZone(ZoneId.systemDefault())

        override fun password(): String = password

        override fun onAuthorized() {
            _lastContact.value = System.currentTimeMillis()
        }

        override fun status(): Map<String, Any?> = linkedMapOf(
            "app" to context.packageName,
            "version" to BuildConfig.VERSION_NAME,
            "deviceId" to settings.deviceId,
            "model" to model(),
            "android" to Build.VERSION.RELEASE,
            "startedAt" to iso.format(Instant.ofEpochMilli(startedAt)),
            "permissions" to linkedMapOf(
                "phone" to calls.hasPhonePermission(),
                "callLog" to calls.hasCallLogPermission(),
            ),
            "defaultSim" to calls.hasDefaultSim(),
            "callState" to calls.trackerState().json,
        )

        override val events: EventStore get() = calls.events

        override suspend fun placeCall(number: String, requestId: String?): PlaceCallResult =
            calls.placeCall(number, requestId)

        override fun callLog(sinceMs: Long?, limit: Int): List<CallLogItem> {
            if (!calls.hasCallLogPermission()) throw NoCallLogPermissionException()
            return calls.callLogForApi(sinceMs, limit)
        }

        private fun model(): String {
            val maker = Build.MANUFACTURER.replaceFirstChar { it.titlecase(Locale.ROOT) }
            return if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL else "$maker ${Build.MODEL}"
        }
    }

    companion object {
        private const val TAG = "PlmedTelefon"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        /** Ostatnie udane zapytanie z PL-Med (ms) - tylko w pamieci. */
        private val _lastContact = MutableStateFlow<Long?>(null)
        val lastContact: StateFlow<Long?> = _lastContact

        fun start(context: Context) {
            context.startForegroundService(Intent(context, WebService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WebService::class.java))
        }
    }
}
