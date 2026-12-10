package com.seniorenlauncher.weather

import android.content.Context
import android.util.Log
import com.seniorenlauncher.R
import com.seniorenlauncher.remote.PhoneState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Today's weather where the phone is, reduced to what an answer to "¿qué tiempo hace?" needs. */
data class Today(
    val nowTemp: Double,
    val code: Int,
    val wind: Double,
    val maxTemp: Double,
    val minTemp: Double,
    val rainMm: Double,
    val rainChance: Int,
    val uvMax: Double,
    /** The local hour the forecast was made for, 0..23. */
    val hourNow: Int = 12,
    /** Chance of rain for each hour of today, local time, index 0 = midnight. */
    val rainByHour: List<Int> = emptyList(),
)

/** The day in one sentence, for the time-and-last-caller answer of the top dome. */
enum class Brief { STORM, RAINING, RAIN_MORNING, RAIN_AFTERNOON, RAIN_NIGHT, VERY_HOT, HOT, COLD, COOL, MILD }

/** One piece of advice, most important first. Each maps to one spoken sentence. */
enum class Advice { STORM, RAIN, VERY_HOT, HOT, COLD, CHILLY, WIND, SUN, GOOD_DAY }

/** The sky in one word, for the three-word cover window and for the spoken summary. */
enum class Sky { CLEAR, CLOUDY, FOG, DRIZZLE, RAIN, SNOW, SHOWERS, STORM, MIXED }

object WeatherAdvice {

    /** WMO weather codes, as Open-Meteo reports them. */
    fun skyOf(code: Int): Sky = when (code) {
        0 -> Sky.CLEAR
        1, 2, 3 -> Sky.CLOUDY
        45, 48 -> Sky.FOG
        51, 53, 55, 56, 57 -> Sky.DRIZZLE
        61, 63, 65, 66, 67 -> Sky.RAIN
        71, 73, 75, 77, 85, 86 -> Sky.SNOW
        80, 81, 82 -> Sky.SHOWERS
        95, 96, 99 -> Sky.STORM
        else -> Sky.MIXED
    }

    /**
     * What to tell her, at most three things, most important first.
     *
     * Tuned for an elderly person in southern Spain rather than the upstream Dutch defaults: the
     * risk there is heat, so heat comes before everything except a storm, and 35 degrees means
     * staying in through the middle of the day. When nothing needs saying she still hears that it
     * is a good day to go out, so the answer never ends on a bare number.
     */
    fun adviceFor(t: Today): List<Advice> {
        val out = mutableListOf<Advice>()
        val sky = skyOf(t.code)
        if (sky == Sky.STORM) {
            out += Advice.STORM
        } else if (t.rainChance >= 50 || t.rainMm >= 1.0 || sky in setOf(Sky.DRIZZLE, Sky.RAIN, Sky.SHOWERS)) {
            out += Advice.RAIN
        }
        when {
            t.maxTemp >= 35 -> out += Advice.VERY_HOT
            t.maxTemp >= 30 -> out += Advice.HOT
            t.minTemp <= 5 -> out += Advice.COLD
            t.maxTemp < 15 -> out += Advice.CHILLY
        }
        if (t.wind >= 40) out += Advice.WIND
        if (t.uvMax >= 7 && Advice.VERY_HOT !in out && Advice.HOT !in out) out += Advice.SUN
        if (out.isEmpty()) out += Advice.GOOD_DAY
        return out.take(3)
    }

    /** When rain counts as likely: an hourly chance at or above this. */
    private const val RAIN_LIKELY = 50

    /**
     * The rest of today in one sentence, the single thing most worth knowing: a storm, then rain
     * and roughly when, then how warm or cold it will feel.
     */
    fun briefFor(t: Today): Brief {
        val sky = skyOf(t.code)
        if (sky == Sky.STORM) return Brief.STORM
        if (sky in setOf(Sky.DRIZZLE, Sky.RAIN, Sky.SHOWERS)) return Brief.RAINING
        val wetHour = t.rainByHour.withIndex()
            .firstOrNull { it.index >= t.hourNow && it.value >= RAIN_LIKELY }?.index
        if (wetHour != null) {
            return when {
                wetHour < 13 -> Brief.RAIN_MORNING
                wetHour < 20 -> Brief.RAIN_AFTERNOON
                else -> Brief.RAIN_NIGHT
            }
        }
        return when {
            t.maxTemp >= 35 -> Brief.VERY_HOT
            t.maxTemp >= 30 -> Brief.HOT
            t.minTemp <= 5 || t.maxTemp < 12 -> Brief.COLD
            t.maxTemp < 19 -> Brief.COOL
            else -> Brief.MILD
        }
    }

    fun brief(context: Context, t: Today): String = context.getString(
        when (briefFor(t)) {
            Brief.STORM -> R.string.weather_brief_storm
            Brief.RAINING -> R.string.weather_brief_raining
            Brief.RAIN_MORNING -> R.string.weather_brief_rain_morning
            Brief.RAIN_AFTERNOON -> R.string.weather_brief_rain_afternoon
            Brief.RAIN_NIGHT -> R.string.weather_brief_rain_night
            Brief.VERY_HOT -> R.string.weather_brief_very_hot
            Brief.HOT -> R.string.weather_brief_hot
            Brief.COLD -> R.string.weather_brief_cold
            Brief.COOL -> R.string.weather_brief_cool
            Brief.MILD -> R.string.weather_brief_mild
        }
    )

    /** Open-Meteo's forecast answer, reduced to [Today]. */
    fun parse(json: String): Today {
        val root = JSONObject(json)
        val current = root.getJSONObject("current")
        val daily = root.getJSONObject("daily")
        val hourly = root.optJSONObject("hourly")?.optJSONArray("precipitation_probability")
        val hourNow = current.optString("time").substringAfter('T', "").take(2).toIntOrNull() ?: 12
        return Today(
            nowTemp = current.getDouble("temperature_2m"),
            code = current.getInt("weather_code"),
            wind = current.getDouble("wind_speed_10m"),
            maxTemp = daily.getJSONArray("temperature_2m_max").getDouble(0),
            minTemp = daily.getJSONArray("temperature_2m_min").getDouble(0),
            rainMm = daily.getJSONArray("precipitation_sum").optDouble(0, 0.0),
            rainChance = daily.getJSONArray("precipitation_probability_max").optInt(0, 0),
            uvMax = daily.getJSONArray("uv_index_max").optDouble(0, 0.0),
            hourNow = hourNow,
            rainByHour = if (hourly == null) emptyList() else List(hourly.length()) { hourly.optInt(it, 0) },
        )
    }

    /** The position rounded to three decimals, about a hundred metres: plenty for the weather. */
    fun forecastUrl(latitude: Double, longitude: Double): String =
        String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f" +
                "&current=temperature_2m,weather_code,wind_speed_10m" +
                "&hourly=precipitation_probability" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_sum," +
                "precipitation_probability_max,uv_index_max&forecast_days=1&timezone=auto",
            latitude, longitude,
        )

    /** The sentences she hears: the day in one line, the numbers, then the advice. */
    fun spoken(context: Context, t: Today): String {
        val summary = brief(context, t) + " " + context.getString(
            R.string.weather_voice_summary,
            context.getString(skySpoken(skyOf(t.code))),
            Math.round(t.nowTemp).toInt(),
            Math.round(t.maxTemp).toInt(),
            Math.round(t.minTemp).toInt(),
        )
        val advice = adviceFor(t).joinToString(" ") { context.getString(adviceSpoken(it)) }
        return "$summary $advice"
    }

    /** The line on the cover window: the temperature and the sky, nothing that needs reading twice. */
    fun shown(context: Context, t: Today): String =
        context.getString(
            R.string.weather_voice_shown,
            Math.round(t.nowTemp).toInt(),
            context.getString(skyShown(skyOf(t.code))),
        )

    private fun skySpoken(sky: Sky) = when (sky) {
        Sky.CLEAR -> R.string.weather_sky_clear_spoken
        Sky.CLOUDY -> R.string.weather_sky_cloudy_spoken
        Sky.FOG -> R.string.weather_sky_fog_spoken
        Sky.DRIZZLE -> R.string.weather_sky_drizzle_spoken
        Sky.RAIN -> R.string.weather_sky_rain_spoken
        Sky.SNOW -> R.string.weather_sky_snow_spoken
        Sky.SHOWERS -> R.string.weather_sky_showers_spoken
        Sky.STORM -> R.string.weather_sky_storm_spoken
        Sky.MIXED -> R.string.weather_sky_mixed_spoken
    }

    private fun skyShown(sky: Sky) = when (sky) {
        Sky.CLEAR -> R.string.weather_sky_clear_shown
        Sky.CLOUDY -> R.string.weather_sky_cloudy_shown
        Sky.FOG -> R.string.weather_sky_fog_shown
        Sky.DRIZZLE, Sky.RAIN, Sky.SHOWERS -> R.string.weather_sky_rain_shown
        Sky.SNOW -> R.string.weather_sky_snow_shown
        Sky.STORM -> R.string.weather_sky_storm_shown
        Sky.MIXED -> R.string.weather_sky_mixed_shown
    }

    private fun adviceSpoken(a: Advice) = when (a) {
        Advice.STORM -> R.string.weather_advice_storm
        Advice.RAIN -> R.string.weather_advice_rain
        Advice.VERY_HOT -> R.string.weather_advice_very_hot
        Advice.HOT -> R.string.weather_advice_hot
        Advice.COLD -> R.string.weather_advice_cold
        Advice.CHILLY -> R.string.weather_advice_chilly
        Advice.WIND -> R.string.weather_advice_wind
        Advice.SUN -> R.string.weather_advice_sun
        Advice.GOOD_DAY -> R.string.weather_advice_good_day
    }
}

object WeatherToday {
    private const val TAG = "WeatherToday"
    private const val PREFS = "weather_today"
    private const val TIMEOUT_MS = 8_000

    @Volatile private var last: Today? = null
    @Volatile private var lastAt = 0L

    /** The last answer, if it is younger than [maxAgeMs]: a dome press should not wait on the network. */
    fun cached(maxAgeMs: Long): Today? =
        last?.takeIf { System.currentTimeMillis() - lastAt < maxAgeMs }

    /**
     * Today's weather where the phone is, or null when it cannot be had.
     *
     * The position is the freshest one the phone already has; when there is none, the last one
     * used for the weather, kept here, so a phone that has not moved still gets an answer.
     */
    suspend fun fetch(context: Context): Today? = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val fix = PhoneState.lastKnownLocation(context)
        val lat: Double
        val lon: Double
        if (fix != null) {
            lat = fix.latitude
            lon = fix.longitude
            prefs.edit().putString("lat", lat.toString()).putString("lon", lon.toString()).apply()
        } else {
            lat = prefs.getString("lat", null)?.toDoubleOrNull() ?: return@withContext null
            lon = prefs.getString("lon", null)?.toDoubleOrNull() ?: return@withContext null
        }
        runCatching {
            val connection = URL(WeatherAdvice.forecastUrl(lat, lon)).openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            try {
                WeatherAdvice.parse(connection.inputStream.bufferedReader().readText()).also {
                    last = it
                    lastAt = System.currentTimeMillis()
                }
            } finally {
                connection.disconnect()
            }
        }.onFailure { Log.w(TAG, "weather fetch failed: ${it.javaClass.simpleName}") }.getOrNull()
    }
}
