package pl.plmed.telefon.modules.settings

import android.content.SharedPreferences

/** SharedPreferences w pamieci. Jak w Androidzie: odczyt wartosci innego typu -> ClassCastException. */
class FakePreferences : SharedPreferences {
    private val values = HashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = HashMap(values)
    override fun getString(key: String, defValue: String?): String? = if (key in values) values[key] as String? else defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        if (key in values) values[key] as MutableSet<String>? else defValues

    override fun getInt(key: String, defValue: Int): Int = if (key in values) values[key] as Int else defValue
    override fun getLong(key: String, defValue: Long): Long = if (key in values) values[key] as Long else defValue
    override fun getFloat(key: String, defValue: Float): Float = if (key in values) values[key] as Float else defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = if (key in values) values[key] as Boolean else defValue
    override fun contains(key: String): Boolean = key in values
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val changes = ArrayList<() -> Unit>()

        private fun change(block: () -> Unit): SharedPreferences.Editor {
            changes += block
            return this
        }

        override fun putString(key: String, value: String?) = change { values[key] = value }
        override fun putStringSet(key: String, set: MutableSet<String>?) = change { values[key] = set }
        override fun putInt(key: String, value: Int) = change { values[key] = value }
        override fun putLong(key: String, value: Long) = change { values[key] = value }
        override fun putFloat(key: String, value: Float) = change { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = change { values[key] = value }
        override fun remove(key: String) = change { values.remove(key) }
        override fun clear() = change { values.clear() }
        override fun commit(): Boolean {
            changes.forEach { it() }
            return true
        }

        override fun apply() {
            commit()
        }
    }
}
