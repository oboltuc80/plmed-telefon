package pl.plmed.telefon.modules.calls

import kotlin.math.abs

/** Wiersz CallLog.Calls (surowe wartosci z dostawcy). */
data class CallLogRow(
    val logId: Long,
    val type: Int,
    val number: String?,
    val presentation: Int,
    val date: Long,
    val durationSec: Long,
)

/** Pozycja GET /calls/log (kontrakt par. 5). */
data class CallLogItem(
    val logId: Long,
    val direction: Direction,
    val result: String,
    val number: String?,
    val numberHidden: Boolean,
    val time: Long,
    val durationSec: Long,
)

/**
 * PL-Med T1: odwzorowanie rejestru polaczen bez zaleznosci od Androida. Stale jak w android.provider.CallLog.Calls
 * (wartosci publiczne, niezmienne od API 1 / 24).
 */
object CallLogModel {
    const val INCOMING_TYPE = 1
    const val OUTGOING_TYPE = 2
    const val MISSED_TYPE = 3
    const val VOICEMAIL_TYPE = 4
    const val REJECTED_TYPE = 5
    const val BLOCKED_TYPE = 6
    const val ANSWERED_EXTERNALLY_TYPE = 7

    const val PRESENTATION_ALLOWED = 1

    /** Wpis dla rozmowy z automatu: czas rozpoczecia +/- tyle (DATE w rejestrze to utworzenie rozmowy w Telecom). */
    const val MATCH_WINDOW_MS = 10_000L

    fun direction(type: Int): Direction = if (type == OUTGOING_TYPE) Direction.OUT else Direction.IN

    fun hidden(row: CallLogRow): Boolean = row.presentation != PRESENTATION_ALLOWED || row.number.isNullOrEmpty()

    fun result(row: CallLogRow): String = when (row.type) {
        INCOMING_TYPE -> "answered"
        OUTGOING_TYPE -> if (row.durationSec > 0) "answered" else "not_connected"
        MISSED_TYPE -> "missed"
        REJECTED_TYPE, BLOCKED_TYPE -> "rejected"
        else -> "other"
    }

    /** `connected` dla `ended`: przychodzaca odebrana na tym telefonie; wychodzaca z czasem rozmowy > 0. */
    fun connected(row: CallLogRow): Boolean = when (row.type) {
        INCOMING_TYPE -> true
        OUTGOING_TYPE -> row.durationSec > 0
        else -> false
    }

    /**
     * Czas rozmowy (kontrakt 0.4): tylko gdy rozmowa byla, inaczej 0 - niektore telefony (Xiaomi) wpisuja przy
     * nieodebranym czas dzwonienia.
     */
    fun durationSec(row: CallLogRow): Long = if (connected(row)) row.durationSec else 0L

    /** `ended`: z wiersza rejestru (source=calllog, z `logId`), bez wiersza - z automatu (source=state). */
    fun ended(id: Long, finish: TrackerAction.Finish, row: CallLogRow?): CallEvent =
        if (row != null) {
            CallEvent(
                id = id, call = finish.call, type = EventType.ENDED, time = finish.endedAt,
                connected = connected(row), durationSec = durationSec(row), source = EndSource.CALLLOG,
                logId = row.logId, startTime = finish.startedAt,
            )
        } else {
            CallEvent(
                id = id, call = finish.call, type = EventType.ENDED, time = finish.endedAt,
                connected = finish.stateConnected, durationSec = finish.stateDurationSec, source = EndSource.STATE,
                startTime = finish.startedAt,
            )
        }

    fun item(row: CallLogRow): CallLogItem {
        val hidden = hidden(row)
        return CallLogItem(
            logId = row.logId,
            direction = direction(row.type),
            result = result(row),
            number = if (hidden) null else row.number,
            numberHidden = hidden,
            time = row.date,
            durationSec = durationSec(row),
        )
    }

    private fun knownType(type: Int) = type in INCOMING_TYPE..ANSWERED_EXTERNALLY_TYPE

    /**
     * Wpis rejestru dla zakonczonej rozmowy: ten sam kierunek, ten sam numer (zastrzezony - wpis bez numeru),
     * czas rozpoczecia w oknie [MATCH_WINDOW_MS]; z kilku - najblizszy czasem. Wpisy z [used] pomijane (dwie rozmowy
     * konczone jednym IDLE nie dostana tego samego wpisu).
     */
    fun match(rows: List<CallLogRow>, call: CallInfo, startedAt: Long, used: Set<Long>): CallLogRow? =
        rows.asSequence()
            .filter { it.logId !in used }
            .filter { abs(it.date - startedAt) <= MATCH_WINDOW_MS }
            .filter { !knownType(it.type) || direction(it.type) == call.direction }
            .filter {
                when {
                    call.numberHidden -> hidden(it)
                    call.number == null -> true // numer nieznany (rozgloszenie bez klucza) - sam kierunek i czas
                    else -> !hidden(it) && PhoneNumbers.sameNumber(it.number, call.number)
                }
            }
            .minByOrNull { abs(it.date - startedAt) }
}
