package com.seniorenlauncher.service

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The wording of "how long ago", which is the half of the missed-call announcement that can be
 * checked without a phone.
 */
class MissedCallsTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour

    @Test
    fun `under a minute is a moment`() {
        assertEquals(Ago.Moment, agoOf(0))
        assertEquals(Ago.Moment, agoOf(59_999))
    }

    @Test
    fun `a clock behind the call log does not produce a negative age`() {
        assertEquals(Ago.Moment, agoOf(-5 * minute))
    }

    @Test
    fun `minutes are counted as minutes`() {
        assertEquals(Ago.Minutes(1), agoOf(minute))
        assertEquals(Ago.Minutes(23), agoOf(23 * minute + 40_000))
        assertEquals(Ago.Minutes(59), agoOf(59 * minute))
    }

    @Test
    fun `an hour is an hour, not fifty-nine minutes`() {
        assertEquals(Ago.Hours(1), agoOf(hour))
        assertEquals(Ago.Hours(1), agoOf(hour + 20 * minute))
    }

    @Test
    fun `hours round to the nearest, the way a person would say it`() {
        assertEquals(Ago.Hours(2), agoOf(hour + 40 * minute))
        assertEquals(Ago.Hours(23), agoOf(23 * hour))
    }

    @Test
    fun `just under a day is yesterday rather than twenty-four hours`() {
        assertEquals(Ago.Days(1), agoOf(day - minute))
        assertEquals(Ago.Days(1), agoOf(day))
    }

    @Test
    fun `older calls are counted in days, even though the window should have excluded them`() {
        // The query only asks for the last day, so this is defence against a clock that moved
        // between the query and the sentence, not an expected case.
        assertEquals(Ago.Days(3), agoOf(3 * day))
    }

    @Test
    fun `the announcement window is a day`() {
        assertEquals(day, MISSED_WINDOW_MS)
    }
}
