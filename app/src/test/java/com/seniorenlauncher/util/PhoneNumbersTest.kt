package com.seniorenlauncher.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneNumbersTest {
    /** What the platform does for a Spanish SIM: nine digits are a subscriber, the rest is not. */
    private fun canonical(number: String?) = PhoneNumbers.canonical(number, "es") { digits, _ ->
        if (digits.length == 9) "+34$digits" else null
    }

    @Test
    fun `the three spellings of one number are the same`() {
        val expected = "+34600000001"
        for (written in listOf("+34 600 00 00 01", "0034600000001", "600-000-001", " 600000001 ")) {
            assertEquals(written, expected, canonical(written))
        }
    }

    @Test
    fun `a withheld number is nobody's`() {
        for (written in listOf(null, "", "  ", "anonymous")) assertNull(canonical(written))
    }

    @Test
    fun `part of a number is not that number`() {
        assertNotEquals(canonical("+34600000001"), canonical("0001"))
        assertNotEquals(canonical("+34600000001"), canonical("+44600000001"))
        assertEquals("1200", canonical("1200"))
    }

    @Test
    fun `each number is kept once, with its photo, and blanks are dropped`() {
        val entries = listOf("Ana" to "600000001", "Ana foto" to "+34600000001", "Nadie" to "", "Pedro" to "600000002")
        val kept = PhoneNumbers.onePerNumber(entries, { canonical(it.second) }, { it.first.endsWith("foto") })
        assertEquals(listOf("Ana foto", "Pedro"), kept.map { it.first })
    }
}
