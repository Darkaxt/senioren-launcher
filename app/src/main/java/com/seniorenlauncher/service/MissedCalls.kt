package com.seniorenlauncher.service

/**
 * What the speaker dome has to say about missed calls, worked out without Android so it can be
 * tested.
 *
 * This exists because of a bug worth remembering: the dome used to read the single most recent row
 * of the call log, whatever its direction, and announce it with "te ha llamado". A call *she* had
 * just made therefore came back to her as a call she had received. The direction was never checked.
 * So the query is now narrowed to missed calls only, and the wording says how long ago, because
 * "someone called you" with no time attached tells her nothing she can act on.
 */

/** The most recent missed call, and how many there are. */
data class Missed(val count: Int, val who: String, val whenMillis: Long)

/**
 * How long ago, in the unit a Spanish sentence would use.
 *
 * Deliberately coarse. "Hace veintitrés minutos" is something she can judge; "hace veintitrés
 * minutos y cuarenta segundos" is noise she has to listen through, and she hears poorly.
 */
sealed interface Ago {
    /** Just now: less than a minute. */
    data object Moment : Ago

    data class Minutes(val n: Int) : Ago

    data class Hours(val n: Int) : Ago

    data class Days(val n: Int) : Ago
}

/** Calls older than this are not announced; see [MISSED_WINDOW_MS]. */
const val MISSED_WINDOW_MS: Long = 24L * 60 * 60 * 1000

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

/**
 * Round [elapsedMillis] to the unit it should be spoken in.
 *
 * Rounds rather than truncates: told at 59 minutes that a call came "hace 59 minutos" is correct but
 * pedantic, and "hace una hora" is what a person would say. A clock that is slightly behind the call
 * log would otherwise produce a negative age, which is reported as a moment rather than as nonsense.
 */
fun agoOf(elapsedMillis: Long): Ago {
    if (elapsedMillis < MINUTE) return Ago.Moment
    if (elapsedMillis < HOUR) return Ago.Minutes((elapsedMillis / MINUTE).toInt())
    if (elapsedMillis < DAY) {
        val hours = Math.round(elapsedMillis.toDouble() / HOUR).toInt()
        return if (hours >= 24) Ago.Days(1) else Ago.Hours(hours)
    }
    return Ago.Days(Math.round(elapsedMillis.toDouble() / DAY).toInt())
}
