package pl.plmed.telefon.modules.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import pl.plmed.telefon.modules.settings.KeyValueStorage
import pl.plmed.telefon.modules.settings.get
import java.security.SecureRandom
import kotlin.random.Random
import kotlin.random.asKotlinRandom

class ServerSettings(
    private val storage: KeyValueStorage,
) {
    var deviceId: String?
        get() = storage.get<String?>(DEVICE_ID)
        set(value) = storage.set(DEVICE_ID, value)

    /** Kontrakt par. 1: port 8084 (Bramka SMS ma 8080 - obie aplikacje moga dzialac na jednym telefonie). */
    val port: Int get() = PORT

    val username: String get() = USERNAME

    private val _password = MutableStateFlow(savedPassword())

    /** Haslo obowiazujace w tej chwili (API i ekran). Zapisane: generowane przy pierwszym uzyciu, potem z parowania. */
    val password: StateFlow<String> = _password

    /**
     * Parowanie (kontrakt par. 8): nowe haslo obowiazuje od razu, ale tylko w pamieci - gdy aplikacja zostanie
     * zamknieta, zanim PL-Med dostanie dane telefonu, wraca zapisane. Potem [keepPassword] albo [revertPassword].
     */
    fun tryPassword(password: String) {
        _password.value = password
    }

    /** PL-Med dostal dane telefonu: obowiazujace haslo zostaje na stale (zapis przed powrotem z funkcji). */
    fun keepPassword(): Boolean = storage.setNow(PASSWORD, _password.value)

    /** PL-Med nie dostal danych telefonu: znowu obowiazuje haslo zapisane. */
    fun revertPassword() {
        _password.value = savedPassword()
    }

    private fun savedPassword(): String = storage.get<String?>(PASSWORD)
        ?: PasswordGenerator.generate().also { storage.set(PASSWORD, it) }

    companion object {
        const val PORT = 8084
        const val USERNAME = "plmed"
        private const val DEVICE_ID = "DEVICE_ID"
        private const val PASSWORD = "password"
    }
}

/** PL-Med T1: haslo 12 znakow bez mylacych sie (0/O/1/l/I) - do przepisania z ekranu telefonu do PL-Med. */
object PasswordGenerator {
    const val LENGTH = 12
    val ALPHABET: String = (('2'..'9') + ('A'..'Z') + ('a'..'z'))
        .filter { it !in "0O1lI" }
        .joinToString("")

    fun generate(random: Random = SecureRandom().asKotlinRandom()): String =
        (1..LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
}
