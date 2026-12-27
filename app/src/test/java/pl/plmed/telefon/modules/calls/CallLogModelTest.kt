package pl.plmed.telefon.modules.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.plmed.telefon.modules.calls.CallLogModel.INCOMING_TYPE
import pl.plmed.telefon.modules.calls.CallLogModel.MISSED_TYPE
import pl.plmed.telefon.modules.calls.CallLogModel.OUTGOING_TYPE
import pl.plmed.telefon.modules.calls.CallLogModel.REJECTED_TYPE

/** PL-Med T1 (kontrakt par. 3 `ended`, par. 5): rejestr polaczen. */
class CallLogModelTest {
    private val t0 = 1_800_000_000_000L

    private fun row(id: Long, type: Int, number: String?, date: Long, dur: Long = 0, presentation: Int = 1) =
        CallLogRow(id, type, number, presentation, date, dur)

    @Test
    fun results() {
        assertEquals("answered", CallLogModel.result(row(1, INCOMING_TYPE, "1", t0, 20)))
        assertEquals("answered", CallLogModel.result(row(1, OUTGOING_TYPE, "1", t0, 5)))
        assertEquals("not_connected", CallLogModel.result(row(1, OUTGOING_TYPE, "1", t0, 0)))
        assertEquals("missed", CallLogModel.result(row(1, MISSED_TYPE, "1", t0)))
        assertEquals("rejected", CallLogModel.result(row(1, REJECTED_TYPE, "1", t0)))
        assertEquals("rejected", CallLogModel.result(row(1, CallLogModel.BLOCKED_TYPE, "1", t0)))
        assertEquals("other", CallLogModel.result(row(1, CallLogModel.VOICEMAIL_TYPE, "1", t0)))
        assertEquals("other", CallLogModel.result(row(1, 1000, "1", t0)))
    }

    @Test
    fun itemHiddenNumber() {
        val item = CallLogModel.item(row(7, INCOMING_TYPE, "", t0, 12, presentation = 2))
        assertNull(item.number)
        assertTrue(item.numberHidden)
        assertEquals(Direction.IN, item.direction)
        assertEquals(12L, item.durationSec)
        val out = CallLogModel.item(row(8, OUTGOING_TYPE, "600100200", t0))
        assertEquals("600100200", out.number)
        assertFalse(out.numberHidden)
        assertEquals(Direction.OUT, out.direction)
    }

    @Test
    fun matchByNumberDirectionAndTime() {
        val call = CallInfo(1, Direction.IN, "+48600100200", false)
        val rows = listOf(
            row(1, INCOMING_TYPE, "600100200", t0 - 60_000, 30), // za wczesnie
            row(2, OUTGOING_TYPE, "600100200", t0 + 500, 30), // inny kierunek
            row(3, INCOMING_TYPE, "700100200", t0 + 500, 30), // inny numer
            row(4, INCOMING_TYPE, "600100200", t0 - 800, 21),
            row(5, MISSED_TYPE, "600100200", t0 + 4_000, 0),
        )
        assertEquals(4L, CallLogModel.match(rows, call, t0, emptySet())?.logId)
        assertEquals(5L, CallLogModel.match(rows, call, t0, setOf(4L))?.logId)
        assertNull(CallLogModel.match(rows, call, t0, setOf(4L, 5L)))
        assertTrue(CallLogModel.connected(rows[3]))
        assertFalse(CallLogModel.connected(rows[4]))
    }

    @Test
    fun matchHidden() {
        val call = CallInfo(1, Direction.IN, null, true)
        val rows = listOf(
            row(1, MISSED_TYPE, "600100200", t0),
            row(2, MISSED_TYPE, "", t0 + 300, presentation = 2),
        )
        assertEquals(2L, CallLogModel.match(rows, call, t0, emptySet())?.logId)
    }

    @Test
    fun outgoingConnectedOnlyWithDuration() {
        assertTrue(CallLogModel.connected(row(1, OUTGOING_TYPE, "1", t0, 1)))
        assertFalse(CallLogModel.connected(row(1, OUTGOING_TYPE, "1", t0, 0)))
    }

    private fun finish(direction: Direction, stateConnected: Boolean?, stateDurationSec: Long) = TrackerAction.Finish(
        CallInfo(1, direction, "600100200", false), t0, t0 + 30_000, stateConnected, stateDurationSec,
    )

    /** Czas z wiersza [type] / [dur] w obu miejscach: `/calls/log` i `ended`. */
    private fun assertDuration(type: Int, dur: Long, connected: Boolean, expected: Long) {
        val r = row(9, type, "600100200", t0, dur)
        assertEquals("/calls/log, typ $type", expected, CallLogModel.item(r).durationSec)
        val e = CallLogModel.ended(2, finish(CallLogModel.direction(type), null, 99), r)
        assertEquals("ended, typ $type", expected, e.durationSec)
        assertEquals("ended, typ $type", connected, e.connected)
    }

    @Test
    fun noDurationWithoutConversation() {
        val types = listOf(
            MISSED_TYPE, REJECTED_TYPE, CallLogModel.BLOCKED_TYPE, CallLogModel.VOICEMAIL_TYPE,
            CallLogModel.ANSWERED_EXTERNALLY_TYPE, 1000,
        )
        for (type in types) assertDuration(type, 11, connected = false, expected = 0)
        assertDuration(INCOMING_TYPE, 20, connected = true, expected = 20)
        assertDuration(OUTGOING_TYPE, 5, connected = true, expected = 5)
        assertDuration(OUTGOING_TYPE, 0, connected = false, expected = 0)
    }

    @Test
    fun endedFromCallLogHasLogId() {
        val e = CallLogModel.ended(2, finish(Direction.IN, false, 0), row(77, INCOMING_TYPE, "600100200", t0, 20))
        assertEquals(77L, e.logId)
        assertEquals(EndSource.CALLLOG, e.source)
        assertEquals(EventType.ENDED, e.type)
        assertEquals(t0 + 30_000, e.time)
    }

    @Test
    fun endedFromStateKeepsStateValuesWithoutLogId() {
        val unknown = CallLogModel.ended(2, finish(Direction.OUT, null, 12), null)
        assertNull(unknown.logId)
        assertNull(unknown.connected)
        assertEquals(12L, unknown.durationSec)
        assertEquals(EndSource.STATE, unknown.source)
        val answered = CallLogModel.ended(3, finish(Direction.IN, true, 20), null)
        assertNull(answered.logId)
        assertEquals(true, answered.connected)
        assertEquals(20L, answered.durationSec)
        assertEquals(t0 + 30_000, answered.time)
    }

    @Test
    fun twoCallsEndedByOneIdleGetDifferentLogIds() {
        val tracker = CallTracker(IdGenerator(MemIdStore()), PhoneState.IDLE)
        tracker.onBroadcast(PhoneState.RINGING, "600100200", true, true, t0)
        tracker.onBroadcast(PhoneState.OFFHOOK, "600100200", true, true, t0 + 2_000)
        tracker.onBroadcast(PhoneState.RINGING, "600100200", true, true, t0 + 6_000) // druga w trakcie rozmowy
        tracker.onBroadcast(PhoneState.OFFHOOK, "600100200", true, true, t0 + 8_000)
        val finishes = tracker.onBroadcast(PhoneState.IDLE, "600100200", true, true, t0 + 20_000)
            .filterIsInstance<TrackerAction.Finish>()
        assertEquals(2, finishes.size)

        // ten sam numer, a wpis 31 jest najblizszy czasem obu rozmowom - rozdziela je dopiero `used`
        val rows = listOf(
            row(31, INCOMING_TYPE, "600100200", t0 + 5_000, 18),
            row(32, MISSED_TYPE, "600100200", t0 + 9_000, 11),
        )
        val used = HashSet<Long>()
        val ended = finishes.map { f ->
            val match = CallLogModel.match(rows, f.call, f.startedAt, used)!!
            used += match.logId
            CallLogModel.ended(1, f, match)
        }
        assertEquals(listOf(31L, 32L), ended.map { it.logId })
        assertEquals(listOf(18L, 0L), ended.map { it.durationSec })
    }
}
