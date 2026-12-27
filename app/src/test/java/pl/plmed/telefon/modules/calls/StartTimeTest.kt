package pl.plmed.telefon.modules.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pl.plmed.telefon.modules.calls.PhoneState.IDLE
import pl.plmed.telefon.modules.calls.PhoneState.OFFHOOK
import pl.plmed.telefon.modules.calls.PhoneState.RINGING

/**
 * PL-Med T1b-2 (kontrakt par. 3): `startTime` w `answered` i `ended` = `time` zdarzenia poczatkowego tej rozmowy.
 * `ended` sprawdzane w obu wariantach: z automatu i z wiersza rejestru o innym czasie. Numer fikcyjny.
 */
class StartTimeTest {
    private val t0 = 1_800_000_000_000L
    private val tracker = CallTracker(IdGenerator(MemIdStore()), IDLE)

    private val started = ArrayList<CallEvent>()
    private val answered = ArrayList<CallEvent>()
    private val finishes = ArrayList<TrackerAction.Finish>()

    private fun rx(state: PhoneState, at: Long) {
        for (a in tracker.onBroadcast(state, "600100200", true, true, t0 + at)) {
            when (a) {
                is TrackerAction.Emit -> {
                    val e = a.toEvent(1)
                    if (e.type == EventType.ANSWERED) answered += e else started += e
                }

                is TrackerAction.Finish -> finishes += a
                is TrackerAction.RequestStarted -> Unit
            }
        }
    }

    private fun assertEnded(startTimes: List<Long>) {
        assertEquals(startTimes, started.map { it.time })
        for (e in started) assertNull(e.type.json, e.startTime)
        assertEquals(startTimes, finishes.map { CallLogModel.ended(1, it, null).startTime })
        val row = CallLogRow(5, CallLogModel.INCOMING_TYPE, "600100200", CallLogModel.PRESENTATION_ALLOWED, t0 + 1_500, 20)
        assertEquals(startTimes, finishes.map { CallLogModel.ended(1, it, row).startTime })
    }

    @Test
    fun incomingAnswered() {
        rx(RINGING, 0)
        rx(OFFHOOK, 3_000)
        rx(IDLE, 23_000)
        assertEquals(listOf(t0), answered.map { it.startTime })
        assertEquals(listOf(t0 + 3_000), answered.map { it.time })
        assertEnded(listOf(t0))
    }

    @Test
    fun incomingMissed() {
        rx(RINGING, 0)
        rx(IDLE, 11_000)
        assertEquals(0, answered.size)
        assertEnded(listOf(t0))
    }

    @Test
    fun outgoing() {
        rx(OFFHOOK, 0)
        rx(IDLE, 30_000)
        assertEquals(EventType.DIALING, started.single().type)
        assertEnded(listOf(t0))
    }

    @Test
    fun secondIncomingDuringCall() {
        rx(RINGING, 0)
        rx(OFFHOOK, 2_000)
        rx(RINGING, 10_000) // druga w trakcie rozmowy
        rx(OFFHOOK, 13_000)
        rx(IDLE, 40_000)
        assertEquals(listOf(t0), answered.map { it.startTime })
        assertEnded(listOf(t0, t0 + 10_000))
    }
}
