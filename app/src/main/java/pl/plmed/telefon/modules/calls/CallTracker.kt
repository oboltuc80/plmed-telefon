package pl.plmed.telefon.modules.calls

import kotlin.math.roundToLong

/** Co automat kaze zrobic po rozgloszeniu PHONE_STATE. */
sealed interface TrackerAction {
    /** Zdarzenie poczatkowe albo `answered` - do wystawienia od razu. */
    data class Emit(
        val type: EventType,
        val call: CallInfo,
        val time: Long,
        val requestId: String? = null,
        /** Poczatek rozmowy - tylko przy `answered`. */
        val startedAt: Long? = null,
    ) : TrackerAction {
        fun toEvent(id: Long) = CallEvent(
            id = id, call = call, type = type, time = time, requestId = requestId, startTime = startedAt,
        )
    }

    /**
     * Koniec rozmowy (IDLE). `ended` powstaje dopiero po odczycie rejestru polaczen; pola `state*` to wynik
     * z samego automatu (source=state), gdy wpisu w rejestrze nie ma. `stateConnected = null` - automat nie wie
     * (wychodzaca: Android nie zglasza odebrania przez druga strone; druga przychodzaca w trakcie rozmowy po
     * OFFHOOK: odebrana albo odrzucona).
     */
    data class Finish(
        val call: CallInfo,
        val startedAt: Long,
        val endedAt: Long,
        val stateConnected: Boolean?,
        val stateDurationSec: Long,
    ) : TrackerAction

    /** Zlecenie z PL-Med (POST /calls) zaczelo wybierac - rozmowa `callId`. */
    data class RequestStarted(val token: Long, val callId: Long) : TrackerAction
}

/**
 * PL-Med T1: automat stanow rozmowy z rozgloszen PHONE_STATE - bez zaleznosci od Androida.
 *
 * Wejscie: stan, numer, czy w rozgloszeniu byl klucz EXTRA_INCOMING_NUMBER, czy aplikacja ma READ_CALL_LOG, czas.
 * - Android wysyla PHONE_STATE kilka razy na jedna zmiane: bez klucza numeru (dla READ_PHONE_STATE) i z kluczem
 *   (dla READ_PHONE_STATE + READ_CALL_LOG). Z READ_CALL_LOG rozgloszenia bez klucza sa pomijane; klucz z pusta
 *   wartoscia = numer zastrzezony. Powtorzenie tego samego stanu nie daje nowego zdarzenia.
 * - RINGING -> `ringing`; OFFHOOK po RINGING -> `answered`; OFFHOOK bez RINGING -> `dialing`; IDLE -> koniec
 *   kazdej trwajacej rozmowy (Finish -> `ended`).
 * - Druga przychodzaca w trakcie rozmowy (RINGING przy OFFHOOK): nowy `callId`, pierwsza rozmowa trwa dalej; Android
 *   nie rozroznia wtedy odebrania od odrzucenia (oba daja OFFHOOK), wiec `answered` nie powstaje - wynik obu rozmow
 *   z rejestru polaczen przy IDLE.
 * - Start w trakcie rozmowy ([initialSystemState] RINGING / OFFHOOK): bez zmyslonego zdarzenia poczatkowego -
 *   trwajaca rozmowa nie jest liczona, pierwsza liczy sie od nastepnego IDLE. Wyjatek: rozgloszenie RINGING
 *   (Android wysyla je przy przejsciu w RINGING, a proces budzi sie wlasnie dla niego) zaczyna nowa rozmowe.
 *
 * Nie jest bezpieczny watkowo - wywolujacy synchronizuje.
 */
class CallTracker(
    private val ids: IdGenerator,
    initialSystemState: PhoneState?,
) {
    private class Tracked(
        val info: CallInfo,
        val startedAt: Long,
        /** zadzwonila w trakcie innej rozmowy (call waiting) */
        val waiting: Boolean,
    ) {
        var answeredAt: Long? = null
        /** OFFHOOK po RINGING rozmowy oczekujacej - odebrana albo odrzucona, nie wiadomo */
        var offhookAt: Long? = null
    }

    private class Pending(val token: Long, val requestId: String?, val number: String, val time: Long)

    /** Ostatni znany stan telefonu. */
    var state: PhoneState
        private set

    /** Trwa rozmowa, ktorej automat nie liczy (start aplikacji w trakcie rozmowy). */
    private var untracked: Boolean

    private val calls = mutableListOf<Tracked>()
    private var ringing: Tracked? = null
    private var pending: Pending? = null
    private var nextToken = 1L

    init {
        when (initialSystemState) {
            null, PhoneState.IDLE -> {
                state = PhoneState.IDLE
                untracked = false
            }

            PhoneState.RINGING, PhoneState.OFFHOOK -> {
                state = initialSystemState
                untracked = true
            }
        }
    }

    /** Zlecenie dzwonienia z PL-Med: najblizsze OFFHOOK bez RINGING (do [PENDING_MS]) dostanie [requestId]. */
    fun expectOutgoing(requestId: String?, number: String, time: Long): Long {
        val token = nextToken++
        pending = Pending(token, requestId, number, time)
        return token
    }

    fun cancelOutgoing(token: Long) {
        if (pending?.token == token) pending = null
    }

    fun onBroadcast(
        newState: PhoneState,
        number: String?,
        hasNumberKey: Boolean,
        callLogPermission: Boolean,
        time: Long,
    ): List<TrackerAction> {
        if (callLogPermission && !hasNumberKey) return emptyList()

        val hidden = hasNumberKey && number.isNullOrEmpty()
        val num = if (hasNumberKey && !number.isNullOrEmpty()) number else null

        pending?.let { if (time - it.time > PENDING_MS) pending = null }

        if (newState == state) {
            // rozgloszenie RINGING po starcie w trakcie dzwonienia: proces obudzil sie dla niego - nowa rozmowa
            if (newState == PhoneState.RINGING && untracked && ringing == null && calls.isEmpty()) {
                untracked = false
                return listOf(startIncoming(num, hidden, time, waiting = false))
            }
            return emptyList()
        }

        val actions = mutableListOf<TrackerAction>()
        when (newState) {
            PhoneState.RINGING -> {
                // z IDLE - zwykla przychodzaca; z OFFHOOK - druga przychodzaca w trakcie rozmowy
                val waiting = state == PhoneState.OFFHOOK
                if (!waiting) untracked = false
                actions += startIncoming(num, hidden, time, waiting)
            }

            PhoneState.OFFHOOK -> {
                if (state == PhoneState.RINGING) {
                    val r = ringing
                    when {
                        r == null -> Unit // dzwonila rozmowa nieliczona - nadal nieliczona
                        r.waiting -> r.offhookAt = time
                        else -> {
                            r.answeredAt = time
                            actions += TrackerAction.Emit(EventType.ANSWERED, r.info, time, startedAt = r.startedAt)
                        }
                    }
                    ringing = null
                } else {
                    // z IDLE: wychodzaca
                    val p = pending?.takeIf { num == null || PhoneNumbers.sameNumber(num, it.number) }
                    val info = CallInfo(
                        callId = ids.next(time),
                        direction = Direction.OUT,
                        number = num ?: p?.number,
                        numberHidden = hidden && p == null,
                    )
                    calls += Tracked(info, time, waiting = false)
                    actions += TrackerAction.Emit(EventType.DIALING, info, time, p?.requestId)
                    if (p != null) {
                        pending = null
                        actions += TrackerAction.RequestStarted(p.token, info.callId)
                    }
                }
            }

            PhoneState.IDLE -> {
                for (c in calls) actions += finish(c, time)
                calls.clear()
                ringing = null
                untracked = false
            }
        }
        state = newState
        return actions
    }

    private fun startIncoming(num: String?, hidden: Boolean, time: Long, waiting: Boolean): TrackerAction {
        val info = CallInfo(ids.next(time), Direction.IN, num, hidden)
        val t = Tracked(info, time, waiting)
        calls += t
        ringing = t
        return TrackerAction.Emit(EventType.RINGING, info, time)
    }

    private fun finish(c: Tracked, end: Long): TrackerAction.Finish {
        val answeredAt = c.answeredAt
        val offhookAt = c.offhookAt
        val (connected, from) = when {
            c.info.direction == Direction.OUT -> null to c.startedAt
            answeredAt != null -> true to answeredAt
            offhookAt != null -> null to offhookAt
            else -> false to end
        }
        return TrackerAction.Finish(
            call = c.info,
            startedAt = c.startedAt,
            endedAt = end,
            stateConnected = connected,
            stateDurationSec = seconds(end - from),
        )
    }

    private fun seconds(ms: Long): Long = if (ms <= 0) 0 else (ms / 1000.0).roundToLong()

    companion object {
        /** Kontrakt par. 4: zlecenie musi zaczac wybierac w ciagu 5 s. */
        const val PENDING_MS = 5_000L
    }
}
