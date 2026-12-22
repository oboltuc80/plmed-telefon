package pl.plmed.telefon.modules.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.plmed.telefon.modules.calls.PhoneState.IDLE
import pl.plmed.telefon.modules.calls.PhoneState.OFFHOOK
import pl.plmed.telefon.modules.calls.PhoneState.RINGING

class MemIdStore(var value: Long = 0L) : IdStore {
    override fun load(): Long = value
    override fun save(value: Long) {
        this.value = value
    }
}

/** PL-Med T1 (zlecenie par. 3): automat stanow rozmowy. Numery testowe fikcyjne. */
class CallTrackerTest {
    private var now = 1_800_000_000_000L

    private fun tracker(initial: PhoneState? = IDLE, store: IdStore = MemIdStore()) =
        CallTracker(IdGenerator(store), initial)

    /** Jedno rozgloszenie; [dt] - ile ms od poprzedniego. */
    private fun CallTracker.rx(
        state: PhoneState,
        number: String?,
        key: Boolean = true,
        perm: Boolean = true,
        dt: Long = 100,
    ): List<TrackerAction> {
        now += dt
        return onBroadcast(state, number, key, perm, now)
    }

    /**
     * Jedna zmiana stanu tak, jak wysyla ja Android przy READ_PHONE_STATE + READ_CALL_LOG: rozgloszenie bez klucza,
     * z kluczem i powtorzenie - w kolejnosci [order] ('n' bez klucza, 'k' z kluczem).
     */
    private fun CallTracker.change(state: PhoneState, number: String?, order: String = "nkk", dt: Long = 100): List<TrackerAction> {
        val out = ArrayList<TrackerAction>()
        var first = true
        for (c in order) {
            out += rx(state, if (c == 'k') number else null, key = c == 'k', dt = if (first) dt else 5)
            first = false
        }
        return out
    }

    private fun List<TrackerAction>.emits() = filterIsInstance<TrackerAction.Emit>()
    private fun List<TrackerAction>.finishes() = filterIsInstance<TrackerAction.Finish>()

    @Test
    fun incomingAnswered() {
        val t = tracker()
        val r = t.change(RINGING, "+48600100200").emits().single()
        assertEquals(EventType.RINGING, r.type)
        assertEquals(Direction.IN, r.call.direction)
        assertEquals("+48600100200", r.call.number)
        assertFalse(r.call.numberHidden)

        val a = t.change(OFFHOOK, "+48600100200", dt = 3_000).emits().single()
        assertEquals(EventType.ANSWERED, a.type)
        assertEquals(r.call.callId, a.call.callId)

        val f = t.change(IDLE, "+48600100200", dt = 20_000).single() as TrackerAction.Finish
        assertEquals(r.call.callId, f.call.callId)
        assertEquals(true, f.stateConnected)
        assertEquals(20L, f.stateDurationSec)
        assertEquals(IDLE, t.state)
    }

    @Test
    fun incomingMissed() {
        val t = tracker()
        val r = t.change(RINGING, "600100200").emits().single()
        val actions = t.change(IDLE, "600100200", dt = 15_000)
        assertTrue(actions.emits().isEmpty())
        val f = actions.finishes().single()
        assertEquals(r.call.callId, f.call.callId)
        assertEquals(false, f.stateConnected)
        assertEquals(0L, f.stateDurationSec)
    }

    @Test
    fun incomingHiddenNumber() {
        val t = tracker()
        // klucz jest, wartosc pusta (albo null) = numer zastrzezony
        val r = t.change(RINGING, "").emits().single()
        assertNull(r.call.number)
        assertTrue(r.call.numberHidden)
        t.change(IDLE, "")

        val r2 = t.change(RINGING, null).emits().single()
        assertNull(r2.call.number)
        assertTrue(r2.call.numberHidden)
    }

    @Test
    fun outgoing() {
        val t = tracker()
        val d = t.change(OFFHOOK, "+48600100200").emits().single()
        assertEquals(EventType.DIALING, d.type)
        assertEquals(Direction.OUT, d.call.direction)
        assertEquals("+48600100200", d.call.number)
        assertNull(d.requestId)

        val f = t.change(IDLE, "+48600100200", dt = 30_000).finishes().single()
        assertEquals(d.call.callId, f.call.callId)
        assertNull(f.stateConnected) // Android nie zglasza odebrania przez druga strone
        assertEquals(30L, f.stateDurationSec)
    }

    @Test
    fun tripleBroadcastsBothOrders() {
        for (order in listOf("nkk", "kkn", "knk", "nnk", "kn")) {
            val t = tracker()
            val all = t.change(RINGING, "600100200", order) +
                t.change(OFFHOOK, "600100200", order) +
                t.change(IDLE, "600100200", order)
            val emits = all.emits()
            assertEquals(order, listOf(EventType.RINGING, EventType.ANSWERED), emits.map { it.type })
            assertTrue(order, emits.all { it.call.number == "600100200" })
            assertEquals(order, 1, all.finishes().size)
        }
    }

    @Test
    fun withoutCallLogPermissionNumberUnknown() {
        val t = tracker()
        val r = t.rx(RINGING, null, key = false, perm = false).emits().single()
        assertNull(r.call.number)
        assertFalse(r.call.numberHidden) // nieznany, nie zastrzezony
        assertTrue(t.rx(RINGING, null, key = false, perm = false).isEmpty())
        assertEquals(EventType.ANSWERED, t.rx(OFFHOOK, null, key = false, perm = false).emits().single().type)
        assertEquals(1, t.rx(IDLE, null, key = false, perm = false).finishes().size)
    }

    @Test
    fun secondIncomingDuringCallAnswered() {
        val t = tracker()
        val a = t.change(RINGING, "600100200").emits().single()
        t.change(OFFHOOK, "600100200", dt = 2_000)

        val b = t.change(RINGING, "700100200", dt = 10_000)
        assertTrue(b.finishes().isEmpty()) // pierwsza trwa dalej
        val bRing = b.emits().single()
        assertEquals(EventType.RINGING, bRing.type)
        assertNotEquals(a.call.callId, bRing.call.callId)
        assertEquals("700100200", bRing.call.number)

        // odebranie drugiej (pierwsza zawieszona): OFFHOOK - bez `answered`, Android nie odroznia od odrzucenia
        assertTrue(t.change(OFFHOOK, "700100200", dt = 3_000).isEmpty())

        val end = t.change(IDLE, "700100200", dt = 30_000).finishes()
        assertEquals(listOf(a.call.callId, bRing.call.callId), end.map { it.call.callId })
        assertEquals(true, end[0].stateConnected)
        assertNull(end[1].stateConnected)
        assertEquals(30L, end[1].stateDurationSec)
    }

    @Test
    fun secondIncomingDuringCallRejected() {
        val t = tracker()
        val a = t.change(RINGING, "600100200").emits().single()
        t.change(OFFHOOK, "600100200", dt = 2_000)
        val b = t.change(RINGING, "700100200", dt = 10_000).emits().single()
        // odrzucenie drugiej: tez OFFHOOK (pierwsza trwa) - bez zdarzenia
        assertTrue(t.change(OFFHOOK, "700100200", dt = 4_000).isEmpty())
        // pierwsza konczy sie pozniej
        val end = t.change(IDLE, "600100200", dt = 60_000).finishes()
        assertEquals(setOf(a.call.callId, b.call.callId), end.map { it.call.callId }.toSet())
        assertEquals(2, end.size)
    }

    @Test
    fun secondIncomingMissedAfterFirstEnded() {
        val t = tracker()
        val a = t.change(RINGING, "600100200").emits().single()
        t.change(OFFHOOK, "600100200", dt = 2_000)
        val b = t.change(RINGING, "700100200", dt = 10_000).emits().single()
        // pierwsza rozlacza sie w trakcie dzwonienia drugiej (stan zostaje RINGING - bez rozgloszenia), druga nieodebrana
        val end = t.change(IDLE, "700100200", dt = 20_000).finishes()
        assertEquals(listOf(a.call.callId, b.call.callId), end.map { it.call.callId })
        assertEquals(false, end[1].stateConnected)
    }

    @Test
    fun startDuringCall() {
        val t = tracker(initial = OFFHOOK)
        assertTrue(t.change(OFFHOOK, "600100200").isEmpty())
        assertTrue(t.change(IDLE, "600100200", dt = 10_000).isEmpty()) // bez zmyslonego zakonczenia
        // pierwsza liczona rozmowa - po IDLE
        assertEquals(EventType.RINGING, t.change(RINGING, "700100200", dt = 5_000).emits().single().type)
    }

    @Test
    fun startDuringRingingWithoutBroadcast() {
        // aplikacja wstala, gdy telefon juz dzwonil (rozgloszenie RINGING poszlo wczesniej): odebranie nie jest `dialing`
        val t = tracker(initial = RINGING)
        assertTrue(t.change(OFFHOOK, "600100200").isEmpty())
        assertTrue(t.change(IDLE, "600100200", dt = 10_000).isEmpty())
        assertEquals(EventType.DIALING, t.change(OFFHOOK, "700100200", dt = 5_000).emits().single().type)
    }

    @Test
    fun processWokenByRingingBroadcast() {
        // proces obudzony rozgloszeniem RINGING: stan systemu przy starcie juz RINGING, rozgloszenie zaczyna rozmowe
        val t = tracker(initial = RINGING)
        val r = t.change(RINGING, "600100200").emits().single()
        assertEquals(EventType.RINGING, r.type)
        assertEquals("600100200", r.call.number)
        assertEquals(EventType.ANSWERED, t.change(OFFHOOK, "600100200").emits().single().type)
        assertEquals(1, t.change(IDLE, "600100200").finishes().size)
    }

    @Test
    fun secondIncomingAfterStartDuringCall() {
        val t = tracker(initial = OFFHOOK)
        val b = t.change(RINGING, "700100200").emits().single()
        assertEquals(EventType.RINGING, b.type)
        assertTrue(t.change(OFFHOOK, "700100200").isEmpty())
        assertEquals(listOf(b.call.callId), t.change(IDLE, "700100200").finishes().map { it.call.callId })
    }

    @Test
    fun requestFromPlmedGetsRequestId() {
        val t = tracker()
        now += 1_000
        val token = t.expectOutgoing("req-1", "+48600100200", now)
        val actions = t.change(OFFHOOK, "+48600100200", dt = 800)
        val d = actions.emits().single()
        assertEquals("req-1", d.requestId)
        val started = actions.filterIsInstance<TrackerAction.RequestStarted>().single()
        assertEquals(token, started.token)
        assertEquals(d.call.callId, started.callId)
    }

    @Test
    fun expiredRequestNotAttached() {
        val t = tracker()
        t.expectOutgoing("req-2", "600100200", now)
        val d = t.change(OFFHOOK, "600100200", dt = 6_000).emits().single()
        assertNull(d.requestId)
        assertTrue(t.change(IDLE, "600100200").none { it is TrackerAction.RequestStarted })
    }

    @Test
    fun requestNotAttachedToOtherNumber() {
        val t = tracker()
        t.expectOutgoing("req-3", "600100200", now)
        val actions = t.change(OFFHOOK, "700100299")
        assertNull(actions.emits().single().requestId)
        assertTrue(actions.none { it is TrackerAction.RequestStarted })
    }

    @Test
    fun idsGrowAfterRestart() {
        val store = MemIdStore()
        val t1 = tracker(store = store)
        val first = t1.change(RINGING, "600100200").emits().single().call.callId
        val ended = t1.change(IDLE, "600100200").finishes().single()
        assertEquals(first, ended.call.callId)

        // "restart": nowy generator z tym samym zapisem, zegar cofniety o godzine
        now -= 3_600_000
        val t2 = tracker(store = store)
        val second = t2.change(RINGING, "600100200").emits().single().call.callId
        assertTrue(second > first)

        // ten sam zapis, zegar do przodu - id = czas w ms
        now += 7_200_000
        val t3 = tracker(store = store)
        val third = t3.change(RINGING, "600100200", order = "k").emits().single().call.callId
        assertEquals(now, third)
    }
}
