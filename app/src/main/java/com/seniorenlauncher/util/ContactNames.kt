package com.seniorenlauncher.util

import com.seniorenlauncher.LauncherApp
import java.text.Normalizer

/**
 * Finding the name she knows, and deciding how to put it in front of her.
 *
 * A name is stored once, spelled the way it is actually spelled, accents and all. That is the
 * spelling the speech engine needs: given "Luis" it says Luis, and the owner heard it do exactly
 * that standing next to her. The accents come off again only where the name is painted somewhere
 * she has to read it, and that direction is the only one that works -- an accent cannot be guessed
 * back out of a name that was saved without one.
 */
object ContactNames {

    /**
     * The name as she reads it: no accents.
     *
     * She has severe low vision in one eye and none in the other, and the cover window fits
     * roughly three words. An acute accent at that size is a speck that may or may not resolve, and
     * resolving it tells her nothing she does not already know about which son this is.
     *
     * Not used on the family's own screens. The sons are reading at arm's length on a lit display,
     * and there "Luís Alberto" is simply his name.
     */
    fun shown(name: String): String =
        Normalizer.normalize(
            Normalizer.normalize(name, Normalizer.Form.NFD).replace(ACCENTS, ""),
            Normalizer.Form.NFC,
        )

    /**
     * The name folded for matching: no accents, no case, no punctuation, single spaces.
     *
     * For anywhere a name typed by one person has to be recognised as a name typed by another -- a
     * caregiver's token written on a laptop against a contact list typed on a phone. One of them
     * will have written Luis for Luís, and neither of them is wrong.
     */
    fun folded(name: String): String =
        shown(name).lowercase()
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("")
            .replace(SPACES, " ")
            .trim()

    /**
     * The name behind a number, as stored.
     *
     * The system address book on this handset is close to empty and she will never edit it, so the
     * caregiver's own contact list is the one that actually has the family in it. Numbers are
     * matched on their last nine digits, because the same person arrives as +34600000011,
     * 0034600000011 or 600000011 depending on who dialled and how it was saved.
     */
    suspend fun forNumber(number: String?): String? {
        val digits = number?.filter(Char::isDigit)?.takeLast(9).orEmpty()
        if (digits.isEmpty()) return null
        return runCatching {
            LauncherApp.instance.database.contactDao().getAllSync()
                .firstOrNull { it.phoneNumber.filter(Char::isDigit).takeLast(9) == digits }
                ?.name
        }.getOrNull()
    }

    private val ACCENTS = Regex("\\p{Mn}+")
    private val SPACES = Regex("\\s+")
}
