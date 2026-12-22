package pl.plmed.telefon.modules.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PL-Med T1 (zlecenie par. 3, kontrakt par. 4): walidacja numeru do wybrania. */
class PhoneNumbersTest {
    @Test
    fun allowed() {
        assertEquals("+48531916916", PhoneNumbers.normalizeForDialing("+48531916916"))
        assertEquals("531916916", PhoneNumbers.normalizeForDialing("531 916 916"))
        assertEquals("112", PhoneNumbers.normalizeForDialing("112"))
        assertEquals("+48531916916", PhoneNumbers.normalizeForDialing("+48 531-916-916"))
        assertEquals("123456789012345", PhoneNumbers.normalizeForDialing("123456789012345"))
    }

    @Test
    fun rejected() {
        for (s in listOf(
            "*21*600100200#", "#31#600100200", "600100200,1", "600100200;1", "600100200p1", "600100200w1",
            "tel:600", "", "  ", "12", "1234567890123456", "++48600100200", "48+600100200", "(22) 1234567",
            "600\t100200", "600.100.200",
        )) {
            assertNull(s, PhoneNumbers.normalizeForDialing(s))
        }
        assertNull(PhoneNumbers.normalizeForDialing(null))
    }

    @Test
    fun sameNumber() {
        assertTrue(PhoneNumbers.sameNumber("+48531916916", "531916916"))
        assertTrue(PhoneNumbers.sameNumber("0048 531 916 916", "+48531916916"))
        assertTrue(PhoneNumbers.sameNumber("112", "112"))
        assertFalse(PhoneNumbers.sameNumber("112", "0112"))
        assertFalse(PhoneNumbers.sameNumber("531916916", "531916917"))
        assertFalse(PhoneNumbers.sameNumber(null, "531916916"))
        assertFalse(PhoneNumbers.sameNumber("", ""))
    }
}
