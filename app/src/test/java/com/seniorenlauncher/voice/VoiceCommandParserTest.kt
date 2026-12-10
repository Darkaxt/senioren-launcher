package com.seniorenlauncher.voice

import com.seniorenlauncher.data.model.QuickContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The microphone dome cannot be tested end to end without her voice, so the part that decides what
 * she meant is tested on its own. The transcripts here are the shapes a Spanish recogniser actually
 * returns: accents dropped or kept, a full stop on the end, "al" instead of "a".
 */
class VoiceCommandParserTest {

    private fun contact(id: Long, name: String, number: String) =
        QuickContact(id = id, name = name, phoneNumber = number)

    private val family = listOf(
        contact(1, "Luis Alberto", "+34600000011"),
        contact(2, "Tomas", "+34600000022"),
    )

    @Test
    fun callsTheRightPersonFromAFirstNameOnly() {
        val command = VoiceCommandParser.parse("Llama a Luís", family)
        assertEquals(VoiceCommand.Call(family[0]), command)
    }

    @Test
    fun acceptsTheWaysSheWouldActuallyAskForACall() {
        for (said in listOf(
            "llamar al Tomas.",
            "Llama a Tomas",
            "quiero hablar con Tomas",
            "telefonea a tomas",
            "marca a Tomas",
            "llama Tomas",
        )) {
            assertEquals(said, VoiceCommand.Call(family[1]), VoiceCommandParser.parse(said, family))
        }
    }

    @Test
    fun readsTheTime() {
        for (said in listOf("¿Qué hora es?", "dime la hora", "hora", "que hora tenemos")) {
            assertEquals(said, VoiceCommand.Time, VoiceCommandParser.parse(said, family))
        }
    }

    @Test
    fun asksWhichOneWhenTwoPeopleShareAFirstName() {
        val twoLuises = listOf(
            contact(1, "Luis Alberto", "+34600000011"),
            contact(3, "Luis Antonio", "+34600000000"),
        )
        val command = VoiceCommandParser.parse("llama a Luis", twoLuises)
        assertTrue("$command", command is VoiceCommand.Ambiguous)
        assertEquals(twoLuises, (command as VoiceCommand.Ambiguous).contacts)
    }

    @Test
    fun prefersTheWholeNameOverASharedFirstName() {
        val twoLuises = listOf(
            contact(1, "Luis Alberto", "+34600000011"),
            contact(3, "Luis Antonio", "+34600000000"),
        )
        assertEquals(
            VoiceCommand.Call(twoLuises[1]),
            VoiceCommandParser.parse("llama a luis antonio", twoLuises),
        )
    }

    @Test
    fun saysNothingRatherThanCallTheWrongPerson() {
        for (said in listOf(
            "",
            "   ",
            "llama a Pedro",            // not in her list
            "pon la radio",             // a command we do not have
            "luis alberto",              // a name with nothing asked about it
        )) {
            assertEquals(said, VoiceCommand.Unknown, VoiceCommandParser.parse(said, family))
        }
    }

    @Test
    fun aNameWithNoContactsAtAllIsNotACall() {
        assertEquals(VoiceCommand.Unknown, VoiceCommandParser.parse("llama a Tomas", emptyList()))
    }

    @Test
    fun theWaysSheAsksAboutTheWeather() {
        for (said in listOf(
            "¿Qué tiempo hace?",
            "que tiempo hace hoy",
            "¿Qué día hace hoy?",
            "que dia hace",
            "¿Va a llover?",
            "el tiempo",
        )) {
            assertEquals(said, VoiceCommand.Weather, VoiceCommandParser.parse(said, family))
        }
    }

    @Test
    fun theDateAndTheHourAreNotTheWeather() {
        assertEquals(VoiceCommand.Unknown, VoiceCommandParser.parse("¿Qué día es hoy?", family))
        assertEquals(VoiceCommand.Time, VoiceCommandParser.parse("¿Qué hora es?", family))
    }
}
