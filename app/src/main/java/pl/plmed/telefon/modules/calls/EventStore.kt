package pl.plmed.telefon.modules.calls

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** Odpowiedz GET /events: zdarzenia i `lastEventId` do nastepnego zapytania (`after`). */
data class EventsPage(val lastEventId: Long, val events: List<CallEvent>)

/**
 * PL-Med T1 (kontrakt par. 1, par. 3): zdarzenia tylko w pamieci, [capacity] ostatnich. Oczekiwanie na nowe
 * zdarzenie bez blokowania watku (StateFlow + coroutine); oczekujacy przerwany (rozlaczony klient, koniec czasu)
 * nie zostawia po sobie nic - [activeWaiters] wraca do zera.
 */
class EventStore(
    private val ids: IdGenerator,
    private val clock: () -> Long = System::currentTimeMillis,
    private val capacity: Int = 200,
) {
    private val lock = Any()
    private val buffer = ArrayDeque<CallEvent>()

    /** id najnowszego zdarzenia w pamieci (0 - brak). */
    private val newest = MutableStateFlow(0L)
    private val waiters = AtomicInteger()

    val activeWaiters: Int get() = waiters.get()

    fun add(build: (id: Long) -> CallEvent): CallEvent = synchronized(lock) {
        val event = build(ids.next(clock()))
        buffer.addLast(event)
        while (buffer.size > capacity) buffer.removeFirst()
        newest.value = event.id
        event
    }

    /** "Od teraz": kazde pozniejsze zdarzenie ma id wieksze od tej wartosci. */
    fun cursorNow(): Long = synchronized(lock) { maxOf(ids.last(), newest.value) }

    fun pageAfter(after: Long): EventsPage = synchronized(lock) {
        val list = buffer.filter { it.id > after }
        EventsPage(if (list.isEmpty()) after else list.last().id, list)
    }

    /** Zdarzenia o id > [after]; gdy brak - czeka na pierwsze najwyzej [waitMs]. */
    suspend fun await(after: Long, waitMs: Long): EventsPage {
        val now = pageAfter(after)
        if (now.events.isNotEmpty() || waitMs <= 0) return now
        waiters.incrementAndGet()
        try {
            withTimeoutOrNull(waitMs) { newest.first { it > after } }
        } finally {
            waiters.decrementAndGet()
        }
        return pageAfter(after)
    }
}
