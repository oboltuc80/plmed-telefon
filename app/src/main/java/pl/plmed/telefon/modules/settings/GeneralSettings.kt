package pl.plmed.telefon.modules.settings

class GeneralSettings(
    private val storage: KeyValueStorage,
) {
    /** "Uruchamiaj przy starcie telefonu" - PL-Med: domyslnie wlaczone (upstream: wylaczone). */
    var autostart: Boolean
        get() = storage.get(AUTOSTART) ?: true
        set(value) = storage.set(AUTOSTART, value)

    /**
     * Usluga ma dzialac: Uruchom = true, Zatrzymaj = false (przywracanie po restarcie procesu i aktualizacji).
     * Domyslnie true - pierwsze otwarcie ekranu uruchamia usluge.
     */
    var serviceWanted: Boolean
        get() = storage.get(SERVICE_WANTED) ?: true
        set(value) = storage.set(SERVICE_WANTED, value)

    companion object {
        private const val AUTOSTART = "autostart"
        private const val SERVICE_WANTED = "service_wanted"
    }
}
