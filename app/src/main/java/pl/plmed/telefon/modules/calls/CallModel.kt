package pl.plmed.telefon.modules.calls

// PL-Med T1: model zdarzen rozmowy - bez zaleznosci od Androida (testy jednostkowe na JVM).
// Kontrakt: __WIEDZA\30_KONTRAKTY\KONTRAKT_PLMed_Telefon_API.md par. 3.

enum class PhoneState(val json: String) {
    IDLE("idle"),
    RINGING("ringing"),
    OFFHOOK("offhook"),
}

enum class Direction(val json: String) {
    IN("in"),
    OUT("out"),
}

enum class EventType(val json: String) {
    RINGING("ringing"),
    ANSWERED("answered"),
    DIALING("dialing"),
    ENDED("ended"),
}

enum class EndSource(val json: String) {
    CALLLOG("calllog"),
    STATE("state"),
}

/** Rozmowa widziana przez automat: numer jak podal Android; null + numberHidden = zastrzezony. */
data class CallInfo(
    val callId: Long,
    val direction: Direction,
    val number: String?,
    val numberHidden: Boolean,
)

/** Zdarzenie wystawiane przez GET /events. Pola dodatkowe tylko dla swoich typow (dialing / answered / ended). */
data class CallEvent(
    val id: Long,
    val call: CallInfo,
    val type: EventType,
    val time: Long,
    val requestId: String? = null,
    val connected: Boolean? = null,
    val durationSec: Long? = null,
    val source: EndSource? = null,
    /** Wpis rejestru polaczen, z ktorego powstalo `ended` (source=calllog); null przy source=state. */
    val logId: Long? = null,
    /** Poczatek rozmowy (`answered` i `ended`): czas jej `ringing` / `dialing` z automatu, nie z rejestru. */
    val startTime: Long? = null,
)
