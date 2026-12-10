package com.seniorenlauncher.data.model

import androidx.annotation.StringRes
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.seniorenlauncher.R

enum class AppTheme { CLASSIC, HIGH_CONTRAST, LIGHT }
enum class LayoutType { GRID_2x3, GRID_3x4, GRID_1x1 }

data class AppSettings(
    val theme: AppTheme = AppTheme.CLASSIC,
    val layout: LayoutType = LayoutType.GRID_2x3,
    val language: String = "nl",
    val nightModeAuto: Boolean = true,
    val visibleApps: Set<String> = setOf("phone", "contacts", "photos", "camera", "sos"),
    val appMappings: Map<String, String> = emptyMap(),
    val settingsLocked: Boolean = false,
    val pinCode: String? = "1234",
    val fallDetectionEnabled: Boolean = false,
    /**
     * How long she has to call off a detected fall before her sons are told.
     *
     * Adjustable from the caregiver app, because nobody can know in advance how often this
     * phone will think a handbag hitting a chair is a fall. Thirty seconds to start with.
     */
    val fallCountdownSeconds: Int = 30,
    val batteryAlertEnabled: Boolean = true,
    val chargingReminderEnabled: Boolean = true,
    val scamProtectionEnabled: Boolean = false,
    val hasCompletedSetup: Boolean = false,
    val privacyAccepted: Boolean = false,
    val userPhoneNumber: String? = null,
    val stepsToday: Int = 0
)

@Entity(tableName = "contacts")
data class QuickContact(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val phoneNumber: String,
    val emoji: String = "👤",
    val color: Long = 0xFF718096,
    val isSosContact: Boolean = false,
    val sortOrder: Int = 0,
    val photoUri: String? = null,
    /**
     * May give the phone commands by SMS. Its own flag rather than "is an SOS contact", because
     * the people who look after the phone and the people who are called when she falls are not
     * the same list: a grandson can be the one who maintains the phone without being woken at
     * night by her alarm.
     */
    @ColumnInfo(defaultValue = "0") val canCommand: Boolean = false
)

@Entity(tableName = "blocked_numbers")
data class BlockedNumber(
    @PrimaryKey val phoneNumber: String,
    val reason: String = "Blocked by remote admin"
)

@Entity(tableName = "medications")
data class Medication(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val dose: String,
    val times: String, 
    val daysOfWeek: String = "1,2,3,4,5,6,7",
    val isTaken: Boolean = false,
    val lastTakenDate: Long = 0,
    val active: Boolean = true,
    val isPending: Boolean = false,
    val stockCount: Int = 0,
    val lowStockThreshold: Int = 5,
    val photoUri: String? = null,
    val lastActionTime: Long = 0
)

@Entity(tableName = "medication_logs")
data class MedicationLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val medicationId: Long,
    val date: Long,
    val time: String,
    val status: String
)

@Entity(tableName = "notes")
data class Note(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val content: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "calendar_events")
data class CalendarEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val dateTime: Long,
    val description: String = ""
)

@Entity(tableName = "emergency_info")
data class EmergencyInfo(
    @PrimaryKey val id: Int = 1,
    val fullName: String = "",
    val birthDate: String = "",
    val address: String = "",
    val bloodType: String = "",
    val allergies: String = "",
    val conditions: String = "",
    val hasPacemaker: Boolean = false,
    val doctorName: String = "",
    val doctorPhone: String = "",
    val iceContactName: String = "",
    val iceContactPhone: String = ""
)

@Entity(tableName = "alarms")
data class AlarmEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hour: Int,
    val minute: Int,
    val label: String,
    val daysOfWeek: String = "",
    val enabled: Boolean = true,
    val soundUri: String? = null,
    val isMorningRoutine: Boolean = false
)

data class AppInfo(
    val id: String,
    @StringRes val nameRes: Int,
    val icon: String,
    val emoji: String,
    val color: Long
)

val ALL_APPS = listOf(
    // Ordered so the first page of a 2x3 grid is exactly the six tiles of the agreed home
    // layout: call, messages, family, photos, camera, emergency. Settings stays last because
    // it is the only route into the protected settings screen and belongs on a later page.
    AppInfo("phone", R.string.call, "📞", "📞", 0xFF38A169),
    AppInfo("whatsapp", R.string.home_tile_whatsapp, "💬", "💬", 0xFF16A34A),
    AppInfo("sms", R.string.messages, "💬", "💬", 0xFF16A34A),
    AppInfo("contacts", R.string.home_tile_family, "👥", "👥", 0xFF2563EB),
    AppInfo("photos", R.string.home_tile_photos, "🖼️", "🖼️", 0xFFB45309),
    AppInfo("camera", R.string.home_tile_camera, "📷", "📷", 0xFF64748B),
    AppInfo("sos", R.string.home_tile_sos, "🆘", "🆘", 0xFFDC2626),
    AppInfo("emergency", R.string.home_tile_emergency, "🏥", "🏥", 0xFFEF4444),
    AppInfo("alarm", R.string.home_tile_alarm, "⏰", "⏰", 0xFFEA580C),
    AppInfo("calendar", R.string.home_tile_calendar, "📅", "📅", 0xFF0D9488),
    AppInfo("meds", R.string.home_tile_meds, "💊", "💊", 0xFFDC2626),
    AppInfo("weather", R.string.home_tile_weather, "🌤️", "🌤️", 0xFF0EA5E9),
    AppInfo("flashlight", R.string.flashlight, "🔦", "🔦", 0xFFFBBF24),
    AppInfo("magnifier", R.string.home_tile_magnifier, "🔍", "🔍", 0xFF6366F1),
    AppInfo("notes", R.string.home_tile_notes, "📝", "📝", 0xFF84CC16),
    AppInfo("radio", R.string.home_tile_radio, "📻", "📻", 0xFFA855F7),
    AppInfo("wifi", R.string.home_tile_wifi, "📶", "📶", 0xFF4A5568),
    AppInfo("bluetooth", R.string.home_tile_bluetooth, "📶", "📶", 0xFF4A5568),
    AppInfo("steps", R.string.home_tile_steps, "🚶", "🚶", 0xFF14B8A6),
    AppInfo("remote_support", R.string.remote_support_title, "👨‍🔧", "👨‍🔧", 0xFF4A5568),
    AppInfo("all_apps", R.string.home_tile_all_apps, "📱", "📱", 0xFF718096),
    AppInfo("settings", R.string.settings, "⚙️", "⚙️", 0xFF718096),
)
