package com.seniorenlauncher.remote

import com.seniorenlauncher.remote.MaintenanceParsing.Command
import com.seniorenlauncher.remote.MaintenanceParsing.Match
import com.seniorenlauncher.remote.MaintenanceParsing.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The maintenance vocabulary. The same text comes by SMS from a son's thumb and over the relay from
 * the caregivers' app, and a wrong reading changes the wrong person, so the forms are pinned here.
 */
class MaintenanceParsingTest {

    @Test
    fun `the dispatcher hands over exactly these commands`() {
        assertTrue(MaintenanceParsing.handles("#CONTACT Ana +34600000001"))
        assertTrue(MaintenanceParsing.handles("#contact_wijzig 3 +34600000001 Ana"))
        assertTrue(MaintenanceParsing.handles("#SOS 2 AAN"))
        assertTrue(MaintenanceParsing.handles("#sos"))
        assertTrue(MaintenanceParsing.handles("#WEKKER_WEG 4"))
        // #SOSTEST or similar words must not be taken for the SOS switch.
        assertFalse(MaintenanceParsing.handles("#SOSTEST"))
        assertFalse(MaintenanceParsing.handles("#WAAR"))
        assertNull(MaintenanceParsing.parse("#WAAR"))
    }

    @Test
    fun `a contact can have a name of several words and the number first or last`() {
        assertEquals(Command.Save("Ana María Pérez", "+34600000001"),
            MaintenanceParsing.parse("#CONTACT Ana María Pérez +34600000001"))
        assertEquals(Command.Save("Ana María", "+34600000001"),
            MaintenanceParsing.parse("#CONTACT +34600000001 Ana María"))
    }

    @Test
    fun `a contact without a name or a number gets the usage back`() {
        assertTrue(MaintenanceParsing.parse("#CONTACT Ana") is Command.Usage)
        assertTrue(MaintenanceParsing.parse("#CONTACT +34600000001") is Command.Usage)
    }

    @Test
    fun `edit carries id, number and the whole name`() {
        assertEquals(Command.Edit(3, "+34600000002", "Pedro Luis"),
            MaintenanceParsing.parse("#CONTACT_WIJZIG 3 +34600000002 Pedro Luis"))
        assertTrue(MaintenanceParsing.parse("#CONTACT_WIJZIG x +34600000002 Pedro") is Command.Usage)
    }

    @Test
    fun `switches take Dutch, English and Spanish words`() {
        assertEquals(Command.Sos(2, true), MaintenanceParsing.parse("#SOS 2 AAN"))
        assertEquals(Command.Sos(2, false), MaintenanceParsing.parse("#SOS 2 no"))
        assertEquals(Command.MayCommand(5, true), MaintenanceParsing.parse("#BEHEER 5 sí"))
        assertEquals(Command.MayCommand(5, false), MaintenanceParsing.parse("#BEHEER 5 OFF"))
        assertTrue(MaintenanceParsing.parse("#SOS 2 maybe") is Command.Usage)
    }

    @Test
    fun `order, photo, unblock and alarm forms`() {
        assertEquals(Command.Order(listOf(3, 1, 2)), MaintenanceParsing.parse("#VOLGORDE 3,1 2 3"))
        assertTrue(MaintenanceParsing.parse("#VOLGORDE 3 x") is Command.Usage)
        assertEquals(Command.RemovePhoto(4), MaintenanceParsing.parse("#FOTO_WEG 4"))
        assertEquals(Command.Unblock("+34600000009"), MaintenanceParsing.parse("#DEBLOKKEER +34 600 000 009"))
        assertEquals(Command.RemoveAlarm(7), MaintenanceParsing.parse("#WEKKER_WEG 7"))
        assertEquals(Command.Remove("Ana María"), MaintenanceParsing.parse("#VERWIJDER_CONTACT Ana María"))
    }

    private val saved = listOf(
        Person(1, "Ana María", "+34600000001"),
        Person(2, "Ana", "600000002"),
        Person(3, "Pedro Luis", "+34600000003"),
    )
    private val book = listOf(Person(-1, "Fontanero", "+34600000099"))

    @Test
    fun `an id, a number in any notation, or an exact name picks one contact`() {
        assertEquals(Match.Saved(3), MaintenanceParsing.resolve("3", saved, book))
        assertEquals(Match.Saved(2), MaintenanceParsing.resolve("+34600000002", saved, book))
        assertEquals(Match.Saved(1), MaintenanceParsing.resolve("0034 600000001".replace(" ", ""), saved, book))
        // "Ana" is contained in "Ana María" too; the exact name wins.
        assertEquals(Match.Saved(2), MaintenanceParsing.resolve("ana", saved, book))
        assertEquals(Match.Saved(3), MaintenanceParsing.resolve("pedro", saved, book))
    }

    @Test
    fun `a name that fits two people is refused rather than guessed`() {
        val two = saved + Person(4, "Ana Belén", "+34600000004")
        val match = MaintenanceParsing.resolve("an", two, book)
        assertTrue(match is Match.Ambiguous)
        assertEquals(3, (match as Match.Ambiguous).names.size)
    }

    @Test
    fun `the address book is searched only when no saved contact fits`() {
        assertEquals(Match.Book("+34600000099", "Fontanero"), MaintenanceParsing.resolve("fontanero", saved, book))
        assertEquals(Match.Book("+34600000099", "Fontanero"), MaintenanceParsing.resolve("600000099", saved, book))
        assertEquals(Match.None, MaintenanceParsing.resolve("+34600000077", saved, book))
        assertEquals(Match.None, MaintenanceParsing.resolve("nadie", saved, book))
    }

    @Test
    fun `reorder puts the listed ids first and keeps the rest in their order`() {
        assertEquals(listOf(3L, 1L, 2L, 4L), MaintenanceParsing.reorder(listOf(1, 2, 3, 4), listOf(3, 1, 99)))
    }

    @Test
    fun `two notations of one Spanish number are the same number`() {
        assertTrue(MaintenanceParsing.sameNumber("+34 600 000 001", "600000001"))
        assertFalse(MaintenanceParsing.sameNumber("", ""))
    }
}
