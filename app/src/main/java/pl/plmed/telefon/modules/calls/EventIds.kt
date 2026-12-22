package pl.plmed.telefon.modules.calls

/** Trwaly zapis ostatniego wydanego id (sama liczba - bez numerow i tresci zdarzen). */
interface IdStore {
    fun load(): Long
    fun save(value: Long)
}

/**
 * PL-Med T1 (kontrakt par. 1): `id` zdarzenia i `callId` rosna takze po restarcie aplikacji:
 * max(poprzedni + 1, czas w ms). Jeden ciag dla obu - wartosci sa unikalne.
 */
class IdGenerator(private val store: IdStore) {
    private var last: Long = store.load()

    @Synchronized
    fun next(nowMs: Long): Long {
        val value = maxOf(last + 1, nowMs)
        last = value
        store.save(value)
        return value
    }

    @Synchronized
    fun last(): Long = last
}
