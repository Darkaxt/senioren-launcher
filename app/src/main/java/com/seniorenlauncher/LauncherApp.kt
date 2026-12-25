package com.seniorenlauncher

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.room.Room
import com.seniorenlauncher.data.db.LauncherDatabase
import com.seniorenlauncher.data.repository.SettingsRepository
import com.seniorenlauncher.remote.RemoteConfig
import com.seniorenlauncher.remote.RemoteWorker
import com.seniorenlauncher.service.CoverOverlay
import com.seniorenlauncher.service.CoverState
import com.seniorenlauncher.service.TorchMemory
import com.seniorenlauncher.service.QuietZone
import com.seniorenlauncher.service.QuietZoneWorker
import com.seniorenlauncher.service.VolumeGuard
import com.seniorenlauncher.util.AddressBookMirror
import com.seniorenlauncher.util.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LauncherApp : Application() {
    lateinit var database: LauncherDatabase private set
    lateinit var settingsRepository: SettingsRepository private set
    
    override fun onCreate() {
        super.onCreate(); instance = this
        
        // MultiInstanceInvalidation zorgt dat database wijzigingen in de SmsReceiver 
        // direct zichtbaar zijn in het hoofdscherm (verschillende processen)
        database = Room.databaseBuilder(this, LauncherDatabase::class.java, "senioren_launcher.db")
            .enableMultiInstanceInvalidation()
            .addMigrations(LauncherDatabase.MIGRATION_9_10)
            .fallbackToDestructiveMigration()
            .build()
        
        settingsRepository = SettingsRepository(this)
        
        val mgr = getSystemService(NotificationManager::class.java)
        
        // SMS Channel
        val smsChannel = NotificationChannel(CH_SMS, getString(R.string.channel_sms_name), NotificationManager.IMPORTANCE_HIGH).apply {
            description = getString(R.string.channel_sms_desc)
            enableLights(true)
            enableVibration(true)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .build()
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), audioAttributes)
        }

        // Medicijnen Channel
        val medsChannel = NotificationChannel(CH_MEDS, getString(R.string.channel_meds_name), NotificationManager.IMPORTANCE_HIGH).apply {
            description = getString(R.string.channel_meds_desc)
            enableLights(true)
            enableVibration(true)
            setShowBadge(true)
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(AudioAttributes.USAGE_ALARM)
                .build()
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), audioAttributes)
        }

        // Wekker Channel
        val alarmChannel = NotificationChannel(CH_ALARM, getString(R.string.channel_alarm_name), NotificationManager.IMPORTANCE_HIGH).apply {
            description = getString(R.string.channel_alarm_desc)
            enableLights(true)
            enableVibration(true)
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(AudioAttributes.USAGE_ALARM)
                .build()
            setSound(null, null) // Geluid wordt door de Activity zelf afgehandeld voor meer controle
        }

        // Agenda Wekker Channel
        val calendarChannel = NotificationChannel(CH_CALENDAR, getString(R.string.channel_calendar_name), NotificationManager.IMPORTANCE_HIGH).apply {
            description = getString(R.string.channel_calendar_desc)
            enableLights(true)
            enableVibration(true)
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(AudioAttributes.USAGE_ALARM)
                .build()
            setSound(null, null) 
        }

        mgr.createNotificationChannels(listOf(
            NotificationChannel(CH_SOS, getString(R.string.channel_sos_name), NotificationManager.IMPORTANCE_HIGH),
            medsChannel,
            smsChannel,
            alarmChannel,
            calendarChannel,
            NotificationChannel(CH_RADIO, getString(R.string.channel_radio_name), NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(CH_BATTERY, getString(R.string.channel_battery_name), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CH_GENERAL, getString(R.string.channel_general_name), NotificationManager.IMPORTANCE_DEFAULT)
        ))

        // The cover. Everything she can do with the phone shut hangs off this: the overlay that
        // replaces emporia's unreadable clock, and the two domes we take over. The call domes
        // stay emporia's. No polling -- the state arrives as a broadcast.
        Speaker.init(this)
        // Remembered first, then the live broadcasts: a reboot with the cover shut has to show her
        // something readable without waiting for the cover to be moved.
        CoverState.restore(this)
        TorchMemory.register(this)
        CoverState.register(this)
        CoroutineScope(Dispatchers.Main).launch {
            CoverState.closed.collect { closed ->
                if (closed) {
                    withContext(Dispatchers.IO) {
                        CoverOverlay.setMissed(CoverOverlay.loadMissedCalls(this@LauncherApp))
                        // The microphone dome needs these the instant she stops speaking.
                        CoverOverlay.setContacts(
                            runCatching { database.contactDao().getAllSync() }.getOrDefault(emptyList())
                        )
                    }
                    CoverOverlay.show(this@LauncherApp)
                } else {
                    CoverOverlay.hide(this@LauncherApp)
                }
            }
        }

        // The relay. Nothing here opens a connection: it reads the address the device owner left,
        // if this is the first launch after setup, and makes sure the quarter-hourly visit is on
        // the books. Everything else waits for a caregiver's text or for that quarter hour.
        // The volume keys are on the outside of the case, where her hands land. Hold whatever the
        // caregivers set, so she cannot silence the phone without anybody knowing.
        VolumeGuard.start(this)

        // And the one exception to it: church. Cheap enough to keep on the books whether or not a
        // zone is set, since with none set the visit reads one boolean and goes back to sleep.
        QuietZoneWorker.schedule(this)
        CoroutineScope(Dispatchers.IO).launch { runCatching { QuietZone.evaluate(this@LauncherApp) } }

        // Every change to her contacts, whoever made it, reaches the address book WhatsApp reads.
        CoroutineScope(Dispatchers.IO).launch {
            database.contactDao().getAll().collect { AddressBookMirror.sync(this@LauncherApp, it) }
        }

        RemoteConfig.adoptManagedConfiguration(this)
        RemoteWorker.schedulePoll(this)
    }

    companion object {
        lateinit var instance: LauncherApp private set
        const val CH_SOS = "sos_channel"
        const val CH_MEDS = "medication_channel_v3"
        const val CH_ALARM = "alarm_channel_v3"
        const val CH_SMS = "sms_v5"
        const val CH_CALENDAR = "calendar_reminder_channel_v5"
        const val CH_RADIO = "radio_channel"
        const val CH_BATTERY = "battery_channel"
        const val CH_GENERAL = "general_channel"
    }
}
