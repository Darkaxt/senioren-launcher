package com.seniorenlauncher.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What she is told about the day is decided here, away from the network and the speaker, so the
 * thresholds can be checked against the days they are meant for.
 */
class WeatherAdviceTest {

    private fun day(
        now: Double = 22.0,
        code: Int = 0,
        wind: Double = 10.0,
        max: Double = 24.0,
        min: Double = 14.0,
        rainMm: Double = 0.0,
        rainChance: Int = 0,
        uv: Double = 4.0,
        hourNow: Int = 9,
        rainByHour: List<Int> = List(24) { 0 },
    ) = Today(now, code, wind, max, min, rainMm, rainChance, uv, hourNow, rainByHour)

    private fun rainFrom(hour: Int) = List(24) { if (it >= hour) 70 else 10 }

    @Test
    fun rainLaterTodayIsToldWithRoughlyWhen() {
        assertEquals(Brief.RAIN_MORNING, WeatherAdvice.briefFor(day(hourNow = 8, rainByHour = rainFrom(11))))
        assertEquals(Brief.RAIN_AFTERNOON, WeatherAdvice.briefFor(day(hourNow = 9, rainByHour = rainFrom(16))))
        assertEquals(Brief.RAIN_NIGHT, WeatherAdvice.briefFor(day(hourNow = 9, rainByHour = rainFrom(21))))
    }

    @Test
    fun rainThatHasAlreadyPassedIsNotForecast() {
        val morningOnly = List(24) { if (it in 6..8) 80 else 0 }
        assertEquals(Brief.MILD, WeatherAdvice.briefFor(day(hourNow = 14, rainByHour = morningOnly)))
    }

    @Test
    fun aStormOrRainFallingNowComesFirst() {
        assertEquals(Brief.STORM, WeatherAdvice.briefFor(day(code = 95, max = 38.0)))
        assertEquals(Brief.RAINING, WeatherAdvice.briefFor(day(code = 63, max = 38.0)))
    }

    @Test
    fun theTemperatureOfTheDayInOneWord() {
        assertEquals(Brief.VERY_HOT, WeatherAdvice.briefFor(day(max = 37.0)))
        assertEquals(Brief.HOT, WeatherAdvice.briefFor(day(max = 31.0)))
        assertEquals(Brief.COOL, WeatherAdvice.briefFor(day(max = 17.0, min = 9.0)))
        assertEquals(Brief.COLD, WeatherAdvice.briefFor(day(max = 14.0, min = 3.0)))
        assertEquals(Brief.MILD, WeatherAdvice.briefFor(day(max = 24.0, min = 14.0)))
    }

    @Test
    fun heatAdviceReplacesTheSunHatAndRainComesBeforeIt() {
        val advice = WeatherAdvice.adviceFor(day(max = 36.0, uv = 9.0, rainChance = 60))
        assertEquals(listOf(Advice.RAIN, Advice.VERY_HOT), advice)
    }

    @Test
    fun neverMoreThanThreeThingsAndNeverNothing() {
        val worst = WeatherAdvice.adviceFor(day(code = 95, max = 36.0, wind = 60.0, uv = 10.0))
        assertTrue(worst.size <= 3)
        assertEquals(Advice.STORM, worst.first())
        assertEquals(listOf(Advice.GOOD_DAY), WeatherAdvice.adviceFor(day()))
    }

    @Test
    fun theForecastAnswerIsReadIncludingTheHourAndTheHourlyRain() {
        val json = """
            {"current":{"time":"2026-12-10T15:45","temperature_2m":13.4,"weather_code":3,"wind_speed_10m":12.0},
             "hourly":{"precipitation_probability":[0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,65,70,40,10,0,0]},
             "daily":{"temperature_2m_max":[16.2],"temperature_2m_min":[8.1],"precipitation_sum":[1.5],
                      "precipitation_probability_max":[70],"uv_index_max":[2.1]}}
        """.trimIndent()
        val today = WeatherAdvice.parse(json)
        assertEquals(15, today.hourNow)
        assertEquals(24, today.rainByHour.size)
        assertEquals(16.2, today.maxTemp, 0.001)
        assertEquals(Brief.RAIN_AFTERNOON, WeatherAdvice.briefFor(today))
    }

    @Test
    fun thePositionSentIsRoundedToAboutAHundredMetres() {
        val url = WeatherAdvice.forecastUrl(40.4168123, -3.7038456)
        assertTrue(url, url.contains("latitude=40.417&longitude=-3.704&"))
    }
}
