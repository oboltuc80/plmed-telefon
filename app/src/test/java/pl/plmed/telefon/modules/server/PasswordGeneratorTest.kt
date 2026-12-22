package pl.plmed.telefon.modules.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordGeneratorTest {
    @Test
    fun lengthAndAlphabet() {
        val seen = HashSet<String>()
        repeat(500) {
            val p = PasswordGenerator.generate()
            assertEquals(12, p.length)
            assertTrue(p, p.all { it in PasswordGenerator.ALPHABET })
            assertFalse(p, p.any { it in "0O1lI" })
            seen += p
        }
        assertEquals(500, seen.size)
        assertFalse(PasswordGenerator.ALPHABET.any { it in "0O1lI" })
    }
}
