package com.seniorenlauncher.voice

import com.seniorenlauncher.data.model.QuickContact
import java.text.Normalizer

/**
 * What she asked for, worked out from what the recogniser heard.
 *
 * Kept as a pure function over a transcript and her contact list, with no Android in it, because
 * this is the part that has to be right and the part that is cheapest to get wrong: the recogniser
 * will hand us "yama a luis", "llamar al luis alberto" and "LLAMA A Tomas." for the same intent,
 * and she will not rephrase a command that did nothing.
 *
 * Only two commands exist on purpose. She has severe low vision in one eye and none in the other
 * and hears poorly, has only ever used feature phones, and the whole point of the launcher is that
 * it never surprises her. A vocabulary she can hold in her head beats one that covers more.
 */
sealed interface VoiceCommand {

    /** Call this person. */
    data class Call(val contact: QuickContact) : VoiceCommand

    /** Say the time, the same thing the loudspeaker dome does. */
    data object Time : VoiceCommand

    /** "¿Qué tiempo hace?": today's weather and what to do about it. */
    data object Weather : VoiceCommand

    /** Heard a name that fits more than one person; she has to say which. */
    data class Ambiguous(val contacts: List<QuickContact>) : VoiceCommand

    /** Heard something, understood none of it. */
    data object Unknown : VoiceCommand
}

object VoiceCommandParser {

    /**
     * Every way of asking for a call we are prepared to recognise, as the stem before the name.
     * Longest first, so "quiero llamar a" is not matched as "llamar a" with "quiero" left in the
     * name. "al" and "a la" are here because "llama al Tomas" is ordinary spoken Spanish.
     */
    private val CALL_PREFIXES = listOf(
        "quiero llamar a la", "quiero llamar al", "quiero llamar a",
        "quiero hablar con la", "quiero hablar con el", "quiero hablar con",
        "puedes llamar a la", "puedes llamar al", "puedes llamar a",
        "telefonea a la", "telefonea al", "telefonea a",
        "llamada a la", "llamada al", "llamada a",
        "llamar a la", "llamar al", "llamar a",
        "llamame a", "llame a la", "llame al", "llame a",
        "marca a la", "marca al", "marca a", "marca el numero de",
        "llama a la", "llama al", "llama a",
        "llamar", "llama", "llame",
    )

    /** Asking for the time. A bare "hora" counts: she is not going to form a sentence every time. */
    private val TIME_PHRASES = listOf(
        "que hora es", "que hora", "dime la hora", "la hora", "hora",
        "que hora tenemos", "me dices la hora",
    )

    /**
     * Asking about the weather. "Qué día hace" is how it is often asked in Spain; "qué día es" is
     * the date, and is deliberately not here.
     */
    private val WEATHER_PHRASES = listOf(
        "que tiempo hace hoy", "que tiempo hace", "que tiempo va a hacer", "que tiempo hara",
        "que dia hace hoy", "que dia hace", "que dia va a hacer",
        "como esta el tiempo", "como esta el dia", "como hace hoy",
        "va a llover", "el tiempo", "tiempo",
    )

    fun parse(transcript: String, contacts: List<QuickContact>): VoiceCommand {
        val said = normalise(transcript)
        if (said.isEmpty()) return VoiceCommand.Unknown

        if (WEATHER_PHRASES.any { said == it || said.startsWith("$it ") || said.endsWith(" $it") }) {
            return VoiceCommand.Weather
        }

        if (TIME_PHRASES.any { said == it || said.startsWith("$it ") || said.endsWith(" $it") }) {
            return VoiceCommand.Time
        }

        val prefix = CALL_PREFIXES.firstOrNull { said == it || said.startsWith("$it ") }
            ?: return VoiceCommand.Unknown
        val spokenName = said.removePrefix(prefix).trim()
        if (spokenName.isEmpty()) return VoiceCommand.Unknown

        val scored = contacts
            .map { it to score(spokenName, normalise(it.name)) }
            .filter { it.second > 0 }
        if (scored.isEmpty()) return VoiceCommand.Unknown

        val best = scored.maxOf { it.second }
        val winners = scored.filter { it.second == best }.map { it.first }
        return if (winners.size == 1) VoiceCommand.Call(winners.first())
        else VoiceCommand.Ambiguous(winners)
    }

    /**
     * How well what she said fits one contact's name. Higher is better, zero is no match.
     *
     * The family is saved with full names ("Luis Alberto") and called by their first ("Luis"), and
     * the recogniser drops or adds the odd word, so a first-name hit has to count even though it is
     * weaker than the whole name. Two people sharing a first name is exactly what
     * [VoiceCommand.Ambiguous] is for, so ties are deliberately kept rather than broken by order.
     */
    private fun score(spokenName: String, contactName: String): Int {
        if (contactName.isEmpty()) return 0
        val spokenWords = spokenName.split(' ').filter { it.isNotEmpty() }
        val nameWords = contactName.split(' ').filter { it.isNotEmpty() }
        if (spokenWords.isEmpty() || nameWords.isEmpty()) return 0

        if (spokenName == contactName) return 5
        // All of the saved name is in what she said, or all of what she said is in the saved name:
        // "luis alberto" against "Luis Alberto Munoz", and "luis" against "Luis Alberto".
        if (nameWords.all { it in spokenWords }) return 4
        if (spokenWords.all { it in nameWords }) return 3
        // A shared first name. Not the same thing as a shared word anywhere, which would match two
        // brothers on a surname.
        if (spokenWords.first() == nameWords.first()) return 2
        if (spokenWords.any { it in nameWords }) return 1
        return 0
    }

    /**
     * Lower case, accents off, punctuation out, single spaces. The recogniser is inconsistent about
     * accents and about a full stop at the end, and neither tells us anything about her intent.
     */
    private fun normalise(text: String): String {
        val folded = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        return folded.map { if (it.isLetterOrDigit() || it == ' ') it else ' ' }
            .joinToString("")
            .trim()
            .replace(Regex(" +"), " ")
    }
}
