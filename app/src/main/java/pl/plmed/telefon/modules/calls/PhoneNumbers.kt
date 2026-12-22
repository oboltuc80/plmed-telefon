package pl.plmed.telefon.modules.calls

object PhoneNumbers {
    // Kontrakt par. 4: opcjonalny '+' i 3-15 cyfr; spacje i myslniki usuwane. Wszystko inne (w tym '*', '#' - kody
    // sterujace: przekierowania, USSD - oraz ',' ';' 'p' 'w' - pauzy i tony) jest odrzucane.
    private val allowed = Regex("^\\+?[0-9]{3,15}$")

    /** Numer do wybrania albo null, gdy niedozwolony. */
    fun normalizeForDialing(raw: String?): String? {
        if (raw == null) return null
        val s = raw.replace(" ", "").replace("-", "")
        return if (allowed.matches(s)) s else null
    }

    /**
     * Czy dwa zapisy numeru to ten sam numer (np. "+48531916916" i "531916916"): porownanie ostatnich 9 cyfr,
     * a przy krotszych numerach - wszystkich cyfr.
     */
    fun sameNumber(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        val da = a.filter { it in '0'..'9' }
        val db = b.filter { it in '0'..'9' }
        if (da.isEmpty() || db.isEmpty()) return false
        if (da.length < 9 || db.length < 9) return da == db
        return da.takeLast(9) == db.takeLast(9)
    }
}
