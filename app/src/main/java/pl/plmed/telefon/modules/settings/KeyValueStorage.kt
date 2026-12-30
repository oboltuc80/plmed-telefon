package pl.plmed.telefon.modules.settings

import com.google.gson.reflect.TypeToken
import java.lang.reflect.Type

interface KeyValueStorage {
    fun <T>set(key: String, value: T)
    fun <T>get(key: String, typeOfT: Type): T?
    fun remove(key: String)

    /** Tekst zapisany na dysk przed powrotem z funkcji; false - zapis sie nie udal. */
    fun setNow(key: String, value: String): Boolean
}

inline fun <reified T> KeyValueStorage.get(key: String): T? {
    return get<T>(key, object : TypeToken<T>() {}.type)
}