package com.seniorenlauncher.util

import com.seniorenlauncher.LauncherApp

/**
 * Turning a phone number into the name she knows.
 *
 * The system address book on this handset is close to empty and she will never edit it, so the
 * caregiver's own contact list is the one that actually has the family in it. Numbers are matched
 * on their last nine digits, because the same person arrives as +34600000011, 0034600000011 or
 * 600000011 depending on who dialled and how it was saved.
 */
object ContactNames {

    suspend fun forNumber(number: String?): String? {
        val digits = number?.filter(Char::isDigit)?.takeLast(9).orEmpty()
        if (digits.isEmpty()) return null
        return runCatching {
            LauncherApp.instance.database.contactDao().getAllSync()
                .firstOrNull { it.phoneNumber.filter(Char::isDigit).takeLast(9) == digits }
                ?.name
        }.getOrNull()
    }
}
