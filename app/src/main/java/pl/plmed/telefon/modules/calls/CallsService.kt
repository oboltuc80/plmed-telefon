package pl.plmed.telefon.modules.calls

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import pl.plmed.telefon.modules.server.PlaceCallResult
import java.util.concurrent.ConcurrentHashMap

/**
 * PL-Med T1: rozmowy telefonu - dzwonienie z PL-Med (placeCall), automat stanow ([CallTracker]) zasilany przez
 * [CallsReceiver], koniec rozmowy z rejestru polaczen, zdarzenia w [events]. Numery tylko w pamieci: bez logow,
 * bez zapisu na dysk (na dysku tylko ostatnie id - liczba).
 */
class CallsService(
    private val context: Context,
) {
    private val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
    private val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
    private val callLog = CallLogReader(context)

    private val ids = IdGenerator(PrefsIdStore(context.getSharedPreferences("plmed_ids", Context.MODE_PRIVATE)))
    val events = EventStore(ids)

    private val lock = Any()
    private val tracker = CallTracker(ids, systemCallState())
    private var lastRequestAt = Long.MIN_VALUE / 2
    private val requests = ConcurrentHashMap<Long, CompletableDeferred<Long>>()

    /** Wpisy rejestru juz przypisane do `ended` (ostatnie [USED_LOG_IDS]). */
    private val usedLogIds = LinkedHashSet<Long>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun hasPhonePermission(): Boolean =
        granted(Manifest.permission.CALL_PHONE) && granted(Manifest.permission.READ_PHONE_STATE)

    fun hasCallLogPermission(): Boolean = granted(Manifest.permission.READ_CALL_LOG)

    fun trackerState(): PhoneState = synchronized(lock) { tracker.state }

    /** Rozgloszenie PHONE_STATE (watek glowny). Zwraca zadanie konczace rozmowe (odczyt rejestru do 3 s) albo null. */
    fun onPhoneState(state: PhoneState, number: String?, hasNumberKey: Boolean, time: Long): Job? {
        val actions = synchronized(lock) {
            tracker.onBroadcast(state, number, hasNumberKey, hasCallLogPermission(), time)
        }
        val finishes = ArrayList<Job>()
        for (a in actions) {
            when (a) {
                is TrackerAction.Emit -> events.add { id ->
                    CallEvent(id = id, call = a.call, type = a.type, time = a.time, requestId = a.requestId)
                }

                is TrackerAction.RequestStarted -> requests.remove(a.token)?.complete(a.callId)
                is TrackerAction.Finish -> finishes += scope.launch { finish(a) }
            }
        }
        if (finishes.isEmpty()) return null
        return scope.launch { finishes.forEach { it.join() } }
    }

    /** Kontrakt par. 3: `ended` po odczycie rejestru polaczen - najwyzej 3 s, co 300 ms; brak wpisu -> z automatu. */
    private suspend fun finish(f: TrackerAction.Finish) {
        var row: CallLogRow? = null
        if (hasCallLogPermission()) {
            val deadline = System.currentTimeMillis() + CALLLOG_WAIT_MS
            while (true) {
                row = try {
                    val rows = callLog.newestSince(f.startedAt - CallLogModel.MATCH_WINDOW_MS, CALLLOG_ROWS)
                    synchronized(usedLogIds) {
                        CallLogModel.match(rows, f.call, f.startedAt, usedLogIds)?.also { remember(it.logId) }
                    }
                } catch (e: SecurityException) {
                    null
                }
                if (row != null || System.currentTimeMillis() >= deadline) break
                delay(CALLLOG_STEP_MS)
            }
        }
        val found = row
        events.add { id ->
            if (found != null) {
                CallEvent(
                    id = id, call = f.call, type = EventType.ENDED, time = f.endedAt,
                    connected = CallLogModel.connected(found), durationSec = found.durationSec,
                    source = EndSource.CALLLOG,
                )
            } else {
                CallEvent(
                    id = id, call = f.call, type = EventType.ENDED, time = f.endedAt,
                    connected = f.stateConnected, durationSec = f.stateDurationSec, source = EndSource.STATE,
                )
            }
        }
    }

    private fun remember(logId: Long) {
        usedLogIds += logId
        while (usedLogIds.size > USED_LOG_IDS) usedLogIds.remove(usedLogIds.first())
    }

    /**
     * Kontrakt par. 4: TelecomManager.placeCall (dziala z tla przy zablokowanym ekranie - nie uruchamia ekranu
     * aplikacji, w odroznieniu od startActivity(ACTION_CALL)). Czeka do 5 s na OFFHOOK.
     */
    @SuppressLint("MissingPermission")
    suspend fun placeCall(number: String, requestId: String?): PlaceCallResult {
        if (!hasPhonePermission()) return PlaceCallResult.NoPermission
        val started = CompletableDeferred<Long>()
        val token: Long
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (now - lastRequestAt < CallTracker.PENDING_MS) return PlaceCallResult.Busy
            if (tracker.state != PhoneState.IDLE) return PlaceCallResult.Busy
            val system = systemCallState()
            if (system != null && system != PhoneState.IDLE) return PlaceCallResult.Busy
            lastRequestAt = now
            token = tracker.expectOutgoing(requestId, number, now)
            requests[token] = started
        }
        try {
            telecomManager.placeCall(Uri.fromParts("tel", number, null), Bundle())
        } catch (e: SecurityException) {
            cancel(token)
            return PlaceCallResult.NoPermission
        }
        val callId = withTimeoutOrNull(CallTracker.PENDING_MS) { started.await() }
        if (callId == null) {
            cancel(token)
            return PlaceCallResult.NotStarted
        }
        return PlaceCallResult.Started(callId)
    }

    private fun cancel(token: Long) {
        synchronized(lock) { tracker.cancelOutgoing(token) }
        requests.remove(token)
    }

    fun callLogForApi(sinceMs: Long?, limit: Int): List<CallLogItem> =
        callLog.forApi(sinceMs, limit).map { CallLogModel.item(it) }

    /**
     * Kontrakt par. 2: false - dwie karty bez domyslnej do polaczen (dzwonienie z PL-Med zatrzyma sie na pytaniu
     * o karte na telefonie).
     */
    @SuppressLint("MissingPermission")
    fun hasDefaultSim(): Boolean {
        if (SubscriptionManager.getDefaultVoiceSubscriptionId() != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            return true
        }
        return try {
            telecomManager.getDefaultOutgoingPhoneAccount("tel") != null ||
                telecomManager.callCapablePhoneAccounts.size <= 1
        } catch (e: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun systemCallState(): PhoneState? = try {
        @Suppress("DEPRECATION")
        when (telephonyManager.callState) {
            TelephonyManager.CALL_STATE_RINGING -> PhoneState.RINGING
            TelephonyManager.CALL_STATE_OFFHOOK -> PhoneState.OFFHOOK
            else -> PhoneState.IDLE
        }
    } catch (e: SecurityException) {
        null
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private class PrefsIdStore(private val prefs: SharedPreferences) : IdStore {
        override fun load(): Long = prefs.getLong(KEY, 0L)
        override fun save(value: Long) {
            prefs.edit().putLong(KEY, value).apply()
        }

        companion object {
            private const val KEY = "last_id"
        }
    }

    companion object {
        private const val CALLLOG_WAIT_MS = 3_000L
        private const val CALLLOG_STEP_MS = 300L
        private const val CALLLOG_ROWS = 20
        private const val USED_LOG_IDS = 50
    }
}
