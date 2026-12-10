package com.seniorenlauncher.data.repository

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.seniorenlauncher.data.model.AppTheme
import com.seniorenlauncher.data.model.AppSettings
import com.seniorenlauncher.data.model.LayoutType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.util.Calendar

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {

    companion object {
        val THEME = stringPreferencesKey("theme")
        val LAYOUT = stringPreferencesKey("layout")
        val LANGUAGE = stringPreferencesKey("language")
        val NIGHT_MODE_AUTO = booleanPreferencesKey("night_mode_auto")
        val FALL_DETECTION = booleanPreferencesKey("fall_detection")
        val FALL_COUNTDOWN = intPreferencesKey("fall_countdown_seconds")
        val BATTERY_ALERT = booleanPreferencesKey("battery_alert")
        val CHARGING_REMINDER = booleanPreferencesKey("charging_reminder")
        val SCAM_PROTECTION = booleanPreferencesKey("scam_protection")
        val PIN_CODE = stringPreferencesKey("pin_code")
        val SETTINGS_LOCKED = booleanPreferencesKey("settings_locked")
        val VISIBLE_APPS = stringPreferencesKey("visible_apps")
        val APP_MAPPINGS = stringPreferencesKey("app_mappings")
        val HAS_COMPLETED_SETUP = booleanPreferencesKey("has_completed_setup")
        val PRIVACY_ACCEPTED = booleanPreferencesKey("privacy_accepted")
        val USER_PHONE_NUMBER = stringPreferencesKey("user_phone_number")
        val SOS_PHONE_NUMBER = stringPreferencesKey("sos_phone_number")
        val STEPS_TODAY = intPreferencesKey("steps_today")
        val LAST_SENSOR_VALUE = floatPreferencesKey("last_sensor_value")
        val LAST_STEPS_UPDATE_DAY = intPreferencesKey("last_steps_update_day")

        /** The church: where the phone should drop to vibration, and how wide that place is. */
        val QUIET_ZONE_LAT = doublePreferencesKey("quiet_zone_lat")
        val QUIET_ZONE_LON = doublePreferencesKey("quiet_zone_lon")
        val QUIET_ZONE_RADIUS = intPreferencesKey("quiet_zone_radius_m")

        /** When the phone was put on vibration for being inside that place, if it is. */
        val QUIET_ZONE_SINCE = longPreferencesKey("quiet_zone_since")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val calendar = Calendar.getInstance()
        val currentDay = calendar.get(Calendar.DAY_OF_YEAR)
        val lastUpdateDay = prefs[LAST_STEPS_UPDATE_DAY] ?: -1
        
        AppSettings(
            theme = try { AppTheme.valueOf(prefs[THEME] ?: AppTheme.CLASSIC.name) } catch(e: Exception) { AppTheme.CLASSIC },
            layout = try { LayoutType.valueOf(prefs[LAYOUT] ?: LayoutType.GRID_2x3.name) } catch(e: Exception) { LayoutType.GRID_2x3 },
            language = prefs[LANGUAGE] ?: "nl",
            nightModeAuto = prefs[NIGHT_MODE_AUTO] ?: true,
            fallDetectionEnabled = prefs[FALL_DETECTION] ?: false,
            fallCountdownSeconds = prefs[FALL_COUNTDOWN] ?: 30,
            batteryAlertEnabled = prefs[BATTERY_ALERT] ?: true,
            chargingReminderEnabled = prefs[CHARGING_REMINDER] ?: true,
            scamProtectionEnabled = prefs[SCAM_PROTECTION] ?: false,
            pinCode = prefs[PIN_CODE] ?: "1234",
            settingsLocked = prefs[SETTINGS_LOCKED] ?: false,
            visibleApps = prefs[VISIBLE_APPS]?.split(",")?.filter { it.isNotEmpty() }?.toSet() ?: AppSettings().visibleApps,
            appMappings = prefs[APP_MAPPINGS]?.let { jsonStr ->
                try {
                    val json = JSONObject(jsonStr)
                    val map = mutableMapOf<String, String>()
                    json.keys().forEach { key -> map[key] = json.getString(key) }
                    map
                } catch(e: Exception) { emptyMap<String, String>() }
            } ?: emptyMap(),
            hasCompletedSetup = prefs[HAS_COMPLETED_SETUP] ?: false,
            privacyAccepted = prefs[PRIVACY_ACCEPTED] ?: false,
            userPhoneNumber = prefs[USER_PHONE_NUMBER],
            stepsToday = if (currentDay == lastUpdateDay) (prefs[STEPS_TODAY] ?: 0) else 0
        )
    }

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val current = settingsFlow.first()
        val updated = transform(current)
        context.dataStore.edit { prefs ->
            prefs[THEME] = updated.theme.name
            prefs[LAYOUT] = updated.layout.name
            prefs[LANGUAGE] = updated.language
            prefs[NIGHT_MODE_AUTO] = updated.nightModeAuto
            prefs[FALL_DETECTION] = updated.fallDetectionEnabled
            prefs[FALL_COUNTDOWN] = updated.fallCountdownSeconds
            prefs[BATTERY_ALERT] = updated.batteryAlertEnabled
            prefs[CHARGING_REMINDER] = updated.chargingReminderEnabled
            prefs[SCAM_PROTECTION] = updated.scamProtectionEnabled
            prefs[PIN_CODE] = updated.pinCode ?: "1234"
            prefs[SETTINGS_LOCKED] = updated.settingsLocked
            prefs[VISIBLE_APPS] = updated.visibleApps.joinToString(",")
            prefs[HAS_COMPLETED_SETUP] = updated.hasCompletedSetup
            prefs[PRIVACY_ACCEPTED] = updated.privacyAccepted
            if (updated.userPhoneNumber != null) prefs[USER_PHONE_NUMBER] = updated.userPhoneNumber
        }
    }

    val sosPhoneNumberFlow: Flow<String?> = context.dataStore.data.map { it[SOS_PHONE_NUMBER] }

    /** The quiet zone, or null if nobody has set one. */
    suspend fun quietZone(): Triple<Double, Double, Int>? {
        val prefs = context.dataStore.data.first()
        val lat = prefs[QUIET_ZONE_LAT] ?: return null
        val lon = prefs[QUIET_ZONE_LON] ?: return null
        return Triple(lat, lon, prefs[QUIET_ZONE_RADIUS] ?: 150)
    }

    suspend fun setQuietZone(latitude: Double, longitude: Double, radiusMetres: Int) {
        context.dataStore.edit {
            it[QUIET_ZONE_LAT] = latitude
            it[QUIET_ZONE_LON] = longitude
            it[QUIET_ZONE_RADIUS] = radiusMetres.coerceIn(30, 2_000)
        }
    }

    suspend fun clearQuietZone() {
        context.dataStore.edit {
            it.remove(QUIET_ZONE_LAT); it.remove(QUIET_ZONE_LON); it.remove(QUIET_ZONE_RADIUS)
        }
    }

    /** Null unless the phone is on vibration right now because of the zone. */
    suspend fun quietSince(): Long? = context.dataStore.data.first()[QUIET_ZONE_SINCE]

    suspend fun setQuietSince(millis: Long?) {
        context.dataStore.edit {
            if (millis == null) it.remove(QUIET_ZONE_SINCE) else it[QUIET_ZONE_SINCE] = millis
        }
    }

    suspend fun setPrivacyAccepted(accepted: Boolean) {
        context.dataStore.edit { it[PRIVACY_ACCEPTED] = accepted }
    }

    suspend fun setSosPhoneNumber(number: String?) {
        context.dataStore.edit {
            if (number == null) it.remove(SOS_PHONE_NUMBER)
            else it[SOS_PHONE_NUMBER] = number
        }
    }

    suspend fun setTheme(theme: AppTheme) {
        context.dataStore.edit { it[THEME] = theme.name }
    }

    suspend fun setLayout(layout: LayoutType) {
        context.dataStore.edit { it[LAYOUT] = layout.name }
    }

    suspend fun setLanguage(lang: String) {
        context.dataStore.edit { it[LANGUAGE] = lang }
    }

    suspend fun setNightModeAuto(enabled: Boolean) {
        context.dataStore.edit { it[NIGHT_MODE_AUTO] = enabled }
    }

    /**
     * Bounded at both ends on purpose. Under ten seconds she cannot reach the phone at all; over
     * five minutes it is not an alarm any more. A caregiver typing a wrong number gets the nearest
     * sane value rather than a silent fall detector.
     */
    suspend fun setFallCountdownSeconds(seconds: Int) {
        context.dataStore.edit { it[FALL_COUNTDOWN] = seconds.coerceIn(10, 300) }
    }

    suspend fun setFallDetection(enabled: Boolean) {
        context.dataStore.edit { it[FALL_DETECTION] = enabled }
    }

    suspend fun setBatteryAlert(enabled: Boolean) {
        context.dataStore.edit { it[BATTERY_ALERT] = enabled }
    }

    suspend fun setChargingReminder(enabled: Boolean) {
        context.dataStore.edit { it[CHARGING_REMINDER] = enabled }
    }

    suspend fun setPinCode(pin: String) {
        context.dataStore.edit { it[PIN_CODE] = pin }
    }

    suspend fun setSettingsLocked(locked: Boolean) {
        context.dataStore.edit { it[SETTINGS_LOCKED] = locked }
    }

    suspend fun setVisibleApps(apps: Set<String>) {
        context.dataStore.edit { it[VISIBLE_APPS] = apps.joinToString(",") }
    }

    suspend fun setAppMappings(mappings: Map<String, String>) {
        val json = JSONObject(mappings)
        context.dataStore.edit { it[APP_MAPPINGS] = json.toString() }
    }

    suspend fun setHasCompletedSetup(completed: Boolean) {
        context.dataStore.edit { it[HAS_COMPLETED_SETUP] = completed }
    }

    suspend fun setUserPhoneNumber(number: String?) {
        context.dataStore.edit {
            if (number == null) it.remove(USER_PHONE_NUMBER)
            else it[USER_PHONE_NUMBER] = number
        }
    }

    suspend fun updateSteps(sensorValue: Float) {
        context.dataStore.edit { prefs ->
            val calendar = Calendar.getInstance()
            val today = calendar.get(Calendar.DAY_OF_YEAR)
            val lastUpdateDay = prefs[LAST_STEPS_UPDATE_DAY] ?: -1
            val lastSensorValue = prefs[LAST_SENSOR_VALUE] ?: sensorValue
            
            var currentSteps = prefs[STEPS_TODAY] ?: 0
            
            if (today != lastUpdateDay) {
                // Nieuwe dag: reset
                currentSteps = 0
                prefs[LAST_STEPS_UPDATE_DAY] = today
            } else {
                // Zelfde dag: bereken verschil
                val diff = sensorValue - lastSensorValue
                if (diff > 0) {
                    currentSteps += diff.toInt()
                } else if (diff < 0) {
                    // Waarschijnlijk reboot: voeg de volledige nieuwe sensorwaarde toe
                    currentSteps += sensorValue.toInt()
                }
            }
            
            prefs[STEPS_TODAY] = currentSteps
            prefs[LAST_SENSOR_VALUE] = sensorValue
        }
    }
}