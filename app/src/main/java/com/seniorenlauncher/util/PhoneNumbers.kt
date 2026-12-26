package com.seniorenlauncher.util

import android.content.Context
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.seniorenlauncher.LauncherApp
import java.util.Locale

/**
 * One answer to "are these the same number".
 *
 * The same person arrives as +34600000001, 0034600000001 or 600000001 depending on who dialled and
 * how it was saved, so numbers are brought to one spelling and then compared whole. Comparing parts
 * of them let a withheld number match everybody and a short one match strangers.
 */
object PhoneNumbers {

    /** One spelling of [number], or null when there is no number in it, as for a withheld caller. */
    fun canonical(
        number: String?,
        country: String,
        toInternational: (number: String, country: String) -> String?,
    ): String? {
        val trimmed = number?.trim().orEmpty()
        val digits = trimmed.filter { it in '0'..'9' }
        if (digits.isEmpty()) return null
        if (trimmed.startsWith("+")) return "+$digits"
        if (digits.startsWith("00") && digits.length > 8) return "+${digits.drop(2)}"
        // Service numbers such as 1200 have no international form and stay as they are.
        return toInternational(digits, country.uppercase(Locale.ROOT)) ?: digits
    }

    fun canonical(number: String?, context: Context = LauncherApp.instance): String? =
        canonical(number, country(context)) { national, region ->
            runCatching { PhoneNumberUtils.formatNumberToE164(national, region) }.getOrNull()
        }

    fun same(a: String?, b: String?, context: Context = LauncherApp.instance): Boolean {
        val first = canonical(a, context) ?: return false
        return first == canonical(b, context)
    }

    fun country(context: Context): String {
        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        return runCatching { telephony?.simCountryIso }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: runCatching { telephony?.networkCountryIso }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: Locale.getDefault().country
    }

    /**
     * Each number once, in the order given, without entries that have no number. Of several entries
     * for one number the first [preferred] one is kept.
     */
    fun <T> onePerNumber(entries: List<T>, canonical: (T) -> String?, preferred: (T) -> Boolean): List<T> =
        entries.mapNotNull { entry -> canonical(entry)?.let { it to entry } }
            .groupBy({ it.first }, { it.second })
            .values.map { same -> same.firstOrNull(preferred) ?: same.first() }
}
