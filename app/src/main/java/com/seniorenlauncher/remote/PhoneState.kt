package com.seniorenlauncher.remote

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.os.BatteryManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.ui.screens.fetchAllDeviceContacts
import kotlinx.coroutines.flow.first
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The one paragraph about the phone that a caregiver actually needs: is it alive, can it ring, and
 * where is it.
 *
 * Every part of it is allowed to be missing. A phone with no location permission, no fix or a
 * silenced ringer must still be able to report what it does know, because "I could not build a
 * complete picture so I said nothing" is the failure mode that leaves a son staring at an empty
 * screen wondering whether the phone is off.
 *
 * Nothing here reads her messages or her call log. Her contact list is reported -- names, numbers,
 * who is called in an emergency -- because the caregivers maintain it, and it goes only to the
 * family's own relay.
 */
object PhoneState {

    private const val TAG = "PhoneState"

    /** How old a position may be before it is not worth sending. */
    private const val STALE_FIX_MS = 60L * 60 * 1000

    /**
     * Suspends because two of the things a caregiver asks about -- the fall countdown and the
     * church circle -- live in the launcher's own settings rather than in the system.
     */
    suspend fun asJson(context: Context): String {
        val battery = batteryLevel(context)
        val fix = lastKnownLocation(context)
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        val settings = runCatching { LauncherApp.instance.settingsRepository.settingsFlow.first() }.getOrNull()
        val zone = runCatching { LauncherApp.instance.settingsRepository.quietZone() }.getOrNull()
        val quietSince = runCatching { LauncherApp.instance.settingsRepository.quietSince() }.getOrNull()

        val ringer = runCatching { audio?.getStreamVolume(AudioManager.STREAM_RING) }.getOrNull()
        val mode = runCatching { audio?.ringerMode }.getOrNull()
        val silent = mode?.let { it != AudioManager.RINGER_MODE_NORMAL } ?: (ringer == 0)

        val own = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val installer = PhoneUpdates.installer(context)

        return RemoteMessages.state(
            at = now(),
            battery = battery.first,
            charging = battery.second,
            ringer = ringer,
            silent = silent,
            dnd = dndName(runCatching { notifications?.currentInterruptionFilter }.getOrNull()),
            latitude = fix?.latitude,
            longitude = fix?.longitude,
            accuracy = fix?.accuracy?.toInt(),
            fixAgeSeconds = fix?.let { (System.currentTimeMillis() - it.time) / 1000 },
            fall = settings?.fallDetectionEnabled,
            fallSeconds = settings?.fallCountdownSeconds,
            quietRadius = zone?.third,
            quiet = zone?.let { quietSince != null },
            versions = RemoteMessages.Versions(
                app = own?.let { PackageInfoCompat.getLongVersionCode(it) },
                appName = own?.versionName,
                installer = installer?.code,
                installerName = installer?.name,
                update = installer?.status,
                approved = installer?.approved,
            ),
            lists = runCatching { lists(context) }
                .onFailure { Log.w(TAG, "could not list the contacts: ${it.javaClass.simpleName}") }
                .getOrNull(),
        )
    }

    /**
     * Her contacts, blocked numbers and alarms, so a caregiver can see and change them without the
     * phone in his hand. Only the launcher's own lists and the names and numbers in the address
     * book; never her messages or her call log.
     */
    private suspend fun lists(context: Context): RemoteMessages.Lists {
        val db = LauncherApp.instance.database
        val saved = db.contactDao().getAllSync().sortedWith(compareBy({ it.sortOrder }, { it.id }))
        val book = fetchAllDeviceContacts(context)
            .filter { entry -> !entry.isMe && saved.none { MaintenanceParsing.sameNumber(it.phoneNumber, entry.number) } }
            .distinctBy { MaintenanceParsing.numberKey(it.number) }
        return RemoteMessages.Lists(
            contacts = saved.map {
                RemoteMessages.Contact(
                    id = it.id,
                    name = it.name,
                    number = it.phoneNumber,
                    sos = it.isSosContact,
                    command = it.canCommand,
                    order = it.sortOrder,
                    photo = ContactMaintenance.photoFingerprint(it.photoUri),
                )
            },
            book = book.map { RemoteMessages.BookEntry(it.name, it.number) },
            blocked = db.blockedDao().getAllSync().map { it.phoneNumber },
            alarms = db.alarmDao().getAllSync().sortedWith(compareBy({ it.hour }, { it.minute })).map {
                RemoteMessages.Alarm(it.id, it.hour, it.minute, it.label, it.enabled)
            },
        )
    }

    fun now(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date())

    /** Level as a percentage, and whether it is on the charger. */
    private fun batteryLevel(context: Context): Pair<Int?, Boolean?> {
        val status: Intent? = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = status?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = status?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val plugged = status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
        return Pair(
            if (level >= 0 && scale > 0) level * 100 / scale else null,
            if (plugged >= 0) plugged != 0 else null,
        )
    }

    private fun dndName(filter: Int?): String? = when (filter) {
        NotificationManager.INTERRUPTION_FILTER_ALL -> "off"
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority"
        NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms"
        NotificationManager.INTERRUPTION_FILTER_NONE -> "all"
        else -> null
    }

    /**
     * The freshest position any provider has already got, without asking for a new fix.
     *
     * Deliberately passive. Turning the GPS on every fifteen minutes to answer a question nobody
     * asked is exactly the battery drain the owner wanted avoided, and the last known position of a
     * woman who does not leave her neighbourhood is almost always good enough. When a caregiver
     * genuinely needs a fresh fix, `#WAAR` asks for one.
     */
    fun lastKnownLocation(context: Context): Location? {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        if (!granted) return null

        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val cutoff = System.currentTimeMillis() - STALE_FIX_MS
        return runCatching {
            manager.allProviders
                .mapNotNull { provider ->
                    @Suppress("MissingPermission")
                    runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
                }
                .filter { it.time >= cutoff }
                .maxByOrNull { it.time }
        }.onFailure { Log.w(TAG, "could not read a position: ${it.javaClass.simpleName}") }.getOrNull()
    }
}
