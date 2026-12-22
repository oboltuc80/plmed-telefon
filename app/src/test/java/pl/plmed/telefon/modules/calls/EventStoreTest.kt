package pl.plmed.telefon.modules.calls

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** PL-Med T1 (kontrakt par. 1, par. 3): zdarzenia w pamieci, 200 ostatnich, rosnaco. */
class EventStoreTest {
    private var now = 1_800_000_000_000L
    private val store = EventStore(IdGenerator(MemIdStore()), clock = { now })

    private fun add() = store.add { id -> CallEvent(id, CallInfo(1, Direction.IN, null, true), EventType.RINGING, now) }

    @Test
    fun keepsLast200Ascending() {
        val ids = (1..250).map { add().id }
        val page = store.pageAfter(0)
        assertEquals(200, page.events.size)
        assertEquals(ids.takeLast(200), page.events.map { it.id })
        assertEquals(ids.last(), page.lastEventId)
    }

    @Test
    fun idsUniqueWithStoppedClock() {
        val a = add().id
        val b = add().id
        assertEquals(now, a)
        assertEquals(a + 1, b)
        assertTrue(store.cursorNow() >= b)
    }

    @Test
    fun awaitWithoutEventsKeepsCursor() = runBlocking {
        val c = store.cursorNow()
        val page = store.await(c, 50)
        assertTrue(page.events.isEmpty())
        assertEquals(c, page.lastEventId)
        assertEquals(0, store.activeWaiters)
    }
}
