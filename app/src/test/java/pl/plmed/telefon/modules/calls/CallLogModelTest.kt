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
}
