package com.seniorenlauncher.util

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The two readings of a name.
 *
 * These are small tests for a small function, but the bug they pin was not small: the phone said
 * "Luis" out loud to a woman who cannot see who is calling, and it was found only because somebody
 * was standing in the room. There is no diagnostic for a mispronounced name.
 */
class ContactNamesTest {

    @Test
    fun `the accents come off for her screen`() {
        assertEquals("Luis Alberto", ContactNames.shown("Luís Alberto"))
        assertEquals("Ernesto", ContactNames.shown("Ernesto"))
        assertEquals("Munoz", ContactNames.shown("Muñoz"))
    }

    @Test
    fun `the case and the spacing stay as they were written`() {
        assertEquals("Luis Alberto", ContactNames.shown("Luís Alberto"))
        assertEquals("LUIS", ContactNames.shown("LUÍS"))
    }

    @Test
    fun `a name with nothing to strip comes back untouched`() {
        assertEquals("Tomas", ContactNames.shown("Tomas"))
        assertEquals("", ContactNames.shown(""))
    }

    @Test
    fun `folding ignores accents, case and punctuation`() {
        assertEquals("luis alberto", ContactNames.folded("Luís Alberto"))
        assertEquals("luis alberto", ContactNames.folded("  LUIS   ALBERTO  "))
        assertEquals("luis alberto", ContactNames.folded("Luís-Alberto"))
    }

    @Test
    fun `two spellings of the same person fold to the same thing`() {
        assertEquals(ContactNames.folded("Luís Alberto"), ContactNames.folded("Luis Alberto"))
        assertEquals(ContactNames.folded("Muñoz"), ContactNames.folded("munoz"))
    }

    @Test
    fun `folding a name that is only punctuation leaves nothing to match on`() {
        assertEquals("", ContactNames.folded("---"))
        assertEquals("", ContactNames.folded("   "))
    }
}
