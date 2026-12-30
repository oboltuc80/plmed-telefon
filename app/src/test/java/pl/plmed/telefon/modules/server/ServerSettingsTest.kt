package pl.plmed.telefon.modules.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.plmed.telefon.modules.settings.FakePreferences
import pl.plmed.telefon.modules.settings.PreferencesStorage
import pl.plmed.telefon.modules.settings.get

/** PL-Med T1c: haslo na czas parowania - w pamieci do chwili, gdy PL-Med dostanie dane telefonu. */
class ServerSettingsTest {
    private val prefs = FakePreferences()

    /** Nowy egzemplarz na tych samych ustawieniach = aplikacja uruchomiona ponownie. */
    private fun restarted() = ServerSettings(PreferencesStorage(prefs, "server"))

    @Test
    fun generatedPasswordStaysAfterRestart() {
        val first = restarted().password.value
        assertEquals(PasswordGenerator.LENGTH, first.length)
        assertEquals(first, restarted().password.value)
    }

    @Test
    fun triedPasswordIsNotSaved() {
        val settings = restarted()
        val old = settings.password.value
        settings.tryPassword(NEW)
        assertEquals(NEW, settings.password.value)
        assertEquals(old, restarted().password.value)
        settings.revertPassword()
        assertEquals(old, settings.password.value)
    }

    @Test
    fun keptPasswordStaysAfterRestart() {
        val settings = restarted()
        assertNotEquals(NEW, settings.password.value)
        settings.tryPassword(NEW)
        assertTrue(settings.keepPassword())
        assertEquals(NEW, settings.password.value)
        assertEquals(NEW, restarted().password.value)
        settings.revertPassword()
        assertEquals(NEW, settings.password.value)
    }

    /** Teksty z PL-Med (haslo, nazwa kliniki) wracaja co do znaku - nie sa czytane jako JSON. */
    @Test
    fun textsComeBackUnchanged() {
        val storage = PreferencesStorage(prefs, "test")
        for (text in listOf("\"Dentus\"", "Gabinet #1", "a//b", "null", "Przychodnia „Zdrowie” s.c.", "0012", "[x]", "")) {
            storage.set("a", text)
            assertEquals(text, storage.get<String>("a"))
            assertTrue(storage.setNow("b", text))
            assertEquals(text, storage.get<String>("b"))
        }
        storage.set("at", 1_800_000_000_000L)
        assertEquals(1_800_000_000_000L, storage.get<Long>("at"))
    }

    companion object {
        private const val NEW = "NoweHaslo234567"
    }
}
