package com.seniorenlauncher.remote

import com.seniorenlauncher.util.ContactNames

/**
 * The maintenance commands, read without Android so they can be tested.
 *
 * The same text arrives by SMS, typed by a son on a small keyboard, and over the relay, built by
 * the caregivers' app. So every form is forgiving about spaces and case but strict about anything
 * that would change the wrong person: a contact is removed by its number, by its id or by a name
 * that fits exactly one person, never by the first name that happens to contain a few letters.
 */
object MaintenanceParsing {

    sealed interface Command {
        /** Add a contact, or rename the one that already has this number. */
        data class Save(val name: String, val number: String) : Command
        data class Edit(val id: Long, val number: String, val name: String) : Command
        data class Remove(val target: String) : Command
        data class Sos(val id: Long, val on: Boolean) : Command
        data class MayCommand(val id: Long, val on: Boolean) : Command
        data class Order(val ids: List<Long>) : Command
        data class RemovePhoto(val id: Long) : Command
        data class Unblock(val number: String) : Command
        data class RemoveAlarm(val id: Long) : Command

        /** Recognised, but not written the way it has to be. [usage] is the correct form. */
        data class Usage(val usage: String) : Command
    }

    private val SOS = Regex("^#SOS(\\s|$)")
    private val NUMBER = Regex("^\\+?[0-9]{3,15}$")

    /** Whether [text] is one of these commands, so the SMS dispatcher can hand it over. */
    fun handles(text: String): Boolean {
        val upper = text.trim().uppercase()
        return SOS.containsMatchIn(upper) || PREFIXES.any { upper.startsWith(it) }
    }

    private val PREFIXES = listOf(
        "#CONTACT", "#VERWIJDER_CONTACT", "#BEHEER", "#VOLGORDE", "#FOTO_WEG", "#DEBLOKKEER", "#WEKKER_WEG",
    )

    fun parse(text: String): Command? {
        val trimmed = text.trim()
        val upper = trimmed.uppercase()
        val words = trimmed.split(Regex("\\s+")).drop(1)
        return when {
            upper.startsWith("#CONTACT_WIJZIG") -> {
                val id = words.getOrNull(0)?.toLongOrNull()
                val number = words.getOrNull(1)?.takeIf { isNumber(it) }
                val name = words.drop(2).joinToString(" ").trim()
                if (id == null || number == null || name.isEmpty()) Command.Usage("#CONTACT_WIJZIG id +34... Nombre")
                else Command.Edit(id, number, name)
            }
            upper.startsWith("#CONTACT") -> {
                val number = words.lastOrNull()?.takeIf { isNumber(it) } ?: words.firstOrNull()?.takeIf { isNumber(it) }
                val name = words.filterIndexed { index, word ->
                    !(word == number && (index == words.lastIndex || index == 0))
                }.joinToString(" ").trim()
                if (number == null || name.isEmpty()) Command.Usage("#CONTACT Nombre +34...")
                else Command.Save(name, number)
            }
            upper.startsWith("#VERWIJDER_CONTACT") -> {
                val target = words.joinToString(" ").trim()
                if (target.isEmpty()) Command.Usage("#VERWIJDER_CONTACT id/+34.../Nombre") else Command.Remove(target)
            }
            SOS.containsMatchIn(upper) -> idAndSwitch(words)?.let { Command.Sos(it.first, it.second) }
                ?: Command.Usage("#SOS id AAN/UIT")
            upper.startsWith("#BEHEER") -> idAndSwitch(words)?.let { Command.MayCommand(it.first, it.second) }
                ?: Command.Usage("#BEHEER id AAN/UIT")
            upper.startsWith("#VOLGORDE") -> {
                val ids = words.flatMap { it.split(',') }.filter { it.isNotBlank() }.map { it.toLongOrNull() }
                if (ids.isEmpty() || ids.any { it == null }) Command.Usage("#VOLGORDE id id id")
                else Command.Order(ids.filterNotNull().distinct())
            }
            upper.startsWith("#FOTO_WEG") -> words.firstOrNull()?.toLongOrNull()?.let { Command.RemovePhoto(it) }
                ?: Command.Usage("#FOTO_WEG id")
            upper.startsWith("#DEBLOKKEER") -> words.joinToString("").takeIf { isNumber(it) }?.let { Command.Unblock(it) }
                ?: Command.Usage("#DEBLOKKEER +34...")
            upper.startsWith("#WEKKER_WEG") -> words.firstOrNull()?.toLongOrNull()?.let { Command.RemoveAlarm(it) }
                ?: Command.Usage("#WEKKER_WEG id")
            else -> null
        }
    }

    fun isNumber(word: String): Boolean = NUMBER.matches(word.replace(" ", ""))

    private fun idAndSwitch(words: List<String>): Pair<Long, Boolean>? {
        val id = words.getOrNull(0)?.toLongOrNull() ?: return null
        val on = when (words.getOrNull(1)?.uppercase()) {
            "AAN", "ON", "SI", "SÍ", "1" -> true
            "UIT", "OFF", "NO", "0" -> false
            else -> return null
        }
        return id to on
    }

    /** The last nine digits: what two ways of writing the same Spanish number have in common. */
    fun numberKey(number: String): String = number.filter { it.isDigit() }.takeLast(9)

    fun sameNumber(a: String, b: String): Boolean {
        val x = numberKey(a)
        return x.isNotEmpty() && x == numberKey(b)
    }

    /** A saved contact, as far as finding the right one is concerned. */
    data class Person(val id: Long, val name: String, val number: String)

    sealed interface Match {
        data class Saved(val id: Long) : Match
        /** Only in the phone's address book: it can be hidden from her lists, not deleted. */
        data class Book(val number: String, val name: String) : Match
        data class Ambiguous(val names: List<String>) : Match
        data object None : Match
    }

    /**
     * Which one contact [target] means: an id, a number, or a name that fits exactly one person.
     * The address book is searched only when no saved contact fits.
     */
    fun resolve(target: String, saved: List<Person>, book: List<Person>): Match {
        val text = target.trim()
        text.toLongOrNull()?.let { id ->
            if (text.length <= 6) saved.firstOrNull { it.id == id }?.let { return Match.Saved(it.id) }
        }
        if (isNumber(text)) {
            saved.firstOrNull { sameNumber(it.number, text) }?.let { return Match.Saved(it.id) }
            book.firstOrNull { sameNumber(it.number, text) }?.let { return Match.Book(it.number, it.name) }
            return Match.None
        }
        val wanted = ContactNames.folded(text)
        if (wanted.isEmpty()) return Match.None
        for (people in listOf(saved, book)) {
            val exact = people.filter { ContactNames.folded(it.name) == wanted }
            val found = exact.ifEmpty { people.filter { ContactNames.folded(it.name).contains(wanted) } }
            when {
                found.size == 1 -> return if (people === saved) Match.Saved(found[0].id)
                    else Match.Book(found[0].number, found[0].name)
                found.size > 1 -> return Match.Ambiguous(found.map { it.name })
            }
        }
        return Match.None
    }

    /**
     * The new positions for [wanted]: the listed ids first, in that order, then everyone else in
     * the order they already had. Ids that are not saved contacts are ignored.
     */
    fun reorder(current: List<Long>, wanted: List<Long>): List<Long> {
        val listed = wanted.filter { it in current }
        return listed + current.filter { it !in listed }
    }
}
