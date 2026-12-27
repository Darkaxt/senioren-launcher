package com.seniorenlauncher.receiver

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.CalendarContract
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.util.Log
import com.seniorenlauncher.service.FallDetectionService
import com.seniorenlauncher.remote.ContactMaintenance
import com.seniorenlauncher.remote.PhoneState
import com.seniorenlauncher.remote.PhoneUpdates
import com.seniorenlauncher.service.QuietZone
import com.seniorenlauncher.util.PermissionUtils
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.tasks.Tasks
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.MainActivity
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.AlarmEntry
import com.seniorenlauncher.data.model.AppTheme
import com.seniorenlauncher.data.model.BlockedNumber
import com.seniorenlauncher.data.model.Medication
import com.seniorenlauncher.data.model.QuickContact
import com.seniorenlauncher.remote.RemoteConfig
import com.seniorenlauncher.remote.RemoteWorker
import com.seniorenlauncher.service.RadioService
import com.seniorenlauncher.service.SOSService
import com.seniorenlauncher.service.SeniorInCallService
import com.seniorenlauncher.util.AlarmScheduler
import com.seniorenlauncher.util.MedicationAlarmScheduler
import com.seniorenlauncher.util.PhoneNumbers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        val fullBody = messages.joinToString("") { it.displayMessageBody ?: "" }
        val address = messages.firstOrNull()?.displayOriginatingAddress ?: context.getString(R.string.sms_unknown_sender)
        val timestamp = messages.firstOrNull()?.timestampMillis ?: System.currentTimeMillis()

        val cleanBody = fullBody.trim()
        val upperBody = cleanBody.uppercase()

        if (upperBody.startsWith("LAUN_") || cleanBody.startsWith("#")) {
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    handleRemoteCommand(context.applicationContext, cleanBody, address)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    Log.e("SmsReceiver", "Afstandscommando afgebroken: ${e.javaClass.simpleName}")
                } finally {
                    pendingResult.finish()
                }
            }
        } else {
            showNotification(context.applicationContext, address, fullBody)
        }

        saveMessageToInbox(context.applicationContext, address, fullBody, timestamp)
    }

    private suspend fun handleRemoteCommand(context: Context, body: String, sender: String) {
        // The doorbell only makes the phone visit its own relay, which knows its caregivers by their
        // token. It gives nothing away and nobody gets an answer, which would cost a text for every
        // press, so it counts from any number: a caregiver's phone with two SIMs may well ring from
        // the one that is not saved here.
        if (body.equals("#SOCKET", ignoreCase = true)) {
            processDoorbell(context)
            return
        }
        val dao = LauncherApp.instance.database.contactDao()
        // Whoever may command the phone: its own flag since database version 10, not "is an SOS
        // contact". The migration gave it to everyone who was an SOS contact before.
        val commanders = dao.getCommandContactsSync()

        if (!isAuthorized(context, sender, commanders)) {
            Log.w("SmsReceiver", "Onbevoegd afstandscommando geweigerd")
            return
        }

        val answer = dispatch(context, body, sender, overRelay = false) ?: return
        sendReply(context, sender, REPLY_PREFIX + answer)
    }

    /**
     * Split [body] into commands, carry them out, and join what they said.
     *
     * No authorisation and no reply: the caller decides both. Over SMS the sender is a number that
     * has to be checked against her contacts and the answer goes back as a text; over the relay the
     * caregiver was authorised by the token he used to connect and the answer goes back down the
     * socket he is already holding. Everything between those two ends is the same code, which is
     * the point -- a second implementation would drift, and the one that drifted would be the SMS
     * path, which is the path that has to work when nothing else does.
     *
     * Returns null when nothing in [body] was a command we know.
     */
    private suspend fun dispatch(context: Context, body: String, sender: String, overRelay: Boolean): String? {
        val results = mutableListOf<String>()
        
        // Split op '#' maar behoud de prefix, of behoud LAUN_ commando's
        val commands = if (body.uppercase().startsWith("LAUN_")) {
            listOf(body.trim())
        } else {
            body.split(Regex("(?=#)")).filter { it.isNotBlank() && it.contains("#") }.map { it.trim() }
        }

        for (cmd in commands) {
            val cmdUpper = cmd.uppercase()
            when {
                // Contacts, SOS, command rights, photos, blocked numbers, alarms. First, because
                // "#CONTACT_WIJZIG" and "#WEKKER_WEG" would otherwise be taken by shorter prefixes.
                ContactMaintenance.handles(cmd) -> results.add(ContactMaintenance.run(context, cmd))
                cmdUpper.contains("LAUN_GELUID") || cmdUpper.contains("LAUN_ZOEK") -> results.add(DeviceCommands.systemCommand(context, cmdUpper))
                cmdUpper == "#SOCKET" -> results.add(processDoorbell(context))
                cmdUpper.startsWith("#WAAR") -> results.add(processLocation(context))
                cmdUpper.startsWith("#SPEAKER") -> {
                    SeniorInCallService.setForceSpeaker(true)
                    results.add(context.getString(R.string.sms_reply_speaker_on))
                }
                cmdUpper.startsWith("#WIFI") -> results.add(DeviceCommands.wifi(context, cmdUpper))
                cmdUpper.startsWith("#BT") || cmdUpper.startsWith("#BLUETOOTH") -> results.add(DeviceCommands.bluetooth(context, cmdUpper))
                cmdUpper.startsWith("#STIL") -> results.add(DeviceCommands.silentMode(context, cmdUpper))
                cmdUpper.startsWith("#BEL_TERUG") -> results.add(processCallMeBack(context, sender))
                cmdUpper.startsWith("#UPDATE") -> results.add(processUpdate(context, cmdUpper, overRelay))
                cmdUpper.startsWith("#PRIVACY") -> results.add(DeviceCommands.privacyStatus(context))
                cmdUpper.startsWith("#THEMA") -> results.add(processTheme(cmd))
                cmdUpper.startsWith("#APP_LIJST") -> results.add(processAppList(context))
                cmdUpper.startsWith("#NOTIFICATIES_WEG") -> results.add(processClearNotifications(context))
                cmdUpper.startsWith("#INFO_PLUS") -> results.add(DeviceCommands.infoPlus(context))
                cmdUpper.startsWith("#VEILIG") -> results.add(processScamProtection(cmdUpper))
                cmdUpper.startsWith("#BLOKKEER") -> results.add(processBlockNumber(cmd))
                cmdUpper.startsWith("#SCHERM_TIJD") -> results.add(DeviceCommands.screenTimeout(context, cmd))
                cmdUpper.startsWith("#LAATSTE_OPROEP") -> results.add(processLastCall(context))
                cmdUpper.startsWith("#SOS_NU") -> results.add(processForceSos(context))
                cmdUpper.startsWith("#VAL") -> results.add(processFall(context, cmd))
                cmdUpper.startsWith("#KERK") -> results.add(processChurch(context, cmd))
                cmdUpper.startsWith("#RESTART") -> results.add(processRestart(context))
                cmdUpper.startsWith("#AGENDA_VANDAAG") -> results.add(processAgendaToday(context))
                cmdUpper.startsWith("#WEKKERS_LIJST") -> results.add(processAlarmsList())
                cmdUpper.startsWith("#VOLUME_MEDIA") -> results.add(DeviceCommands.mediaVolume(context, cmd))
                cmdUpper.startsWith("#NETWERK") -> results.add(DeviceCommands.networkInfo(context))
                cmdUpper.startsWith("#RADIO_STOP") -> results.add(processRadioStop(context))
                cmdUpper.startsWith("#OPEN") -> results.add(processOpenApp(context, cmd))
                cmdUpper.startsWith("#WEKKER") -> results.add(processAlarm(context, cmd))
                cmdUpper.startsWith("#MEDICIJN") -> results.add(processMedication(context, cmd))
                cmdUpper.startsWith("#VOORRAAD") -> results.add(processStock(cmd))
                cmdUpper.startsWith("#AGENDA") -> results.add(processCalendar(context, cmd))
                cmdUpper.startsWith("#STATUS") -> results.add(DeviceCommands.status(context))
                cmdUpper.startsWith("#STAPPEN") -> results.add(processStepsStatus())
                cmdUpper.startsWith("#BERICHT") -> results.add(processPopupMessage(context, cmd))
                cmdUpper.startsWith("#PING") -> results.add(processPing(context))
                cmdUpper.startsWith("#FLASH") || cmdUpper.startsWith("#FLASHLIGHT") -> results.add(DeviceCommands.flashlight(context, cmdUpper))
                cmdUpper.startsWith("#HELDER") -> results.add(DeviceCommands.brightness(context, cmd))
                cmdUpper.startsWith("#VOLUME") -> results.add(DeviceCommands.volume(context, cmd))
                cmdUpper.startsWith("#SLOT") -> results.add(processLockSettings(cmd))
                cmdUpper.startsWith("#PIN") -> results.add(processChangePin(cmd))
                cmdUpper.startsWith("#LAMP_AUTO") -> results.add(DeviceCommands.flashlightAuto(context, cmdUpper))
                cmdUpper.startsWith("#LAMP") -> results.add(DeviceCommands.flashlight(context, cmdUpper))
                cmdUpper.startsWith("#KNIPPER") -> results.add(DeviceCommands.flashlightBlink(context))
                cmdUpper.startsWith("#HULP") || cmdUpper.startsWith("#HELP") -> {
                    sendHelpMessages(context, sender)
                    results.add(context.getString(R.string.sms_reply_help_sent))
                }
            }
        }

        return results.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun isAuthorized(context: Context, sender: String, commanders: List<QuickContact>): Boolean {
        return isAuthorizedSmsSender(sender, commanders.map { it.phoneNumber }, PhoneNumbers.country(context)) { number, region ->
            runCatching { PhoneNumberUtils.formatNumberToE164(number, region) }.getOrNull()
        }
    }

    private fun processCallMeBack(context: Context, sender: String): String {
        return try {
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:$sender")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            context.getString(R.string.sms_reply_callback_ok)
        } catch (e: Exception) { context.getString(R.string.sms_reply_callback_error) }
    }

    /**
     * `#UPDATE 1798400000 30 4`: in the caregivers' app, somebody who may do so let the phone install
     * exactly these versions. Only over the relay, which knows who that is; a text message does not.
     */
    private fun processUpdate(context: Context, command: String, overRelay: Boolean): String {
        if (!overRelay) return context.getString(R.string.sms_reply_update_only_app)
        val approved = PhoneUpdates.approve(context, command.removePrefix("#UPDATE").trim())
        return context.getString(if (approved) R.string.sms_reply_update_tonight else R.string.sms_reply_update_refused)
    }

    private suspend fun processTheme(body: String): String {
        val theme = when {
            body.contains("1") || body.contains("KLASSIEK") -> AppTheme.CLASSIC
            body.contains("2") || body.contains("CONTRAST") -> AppTheme.HIGH_CONTRAST
            body.contains("3") || body.contains("LICHT") -> AppTheme.LIGHT
            else -> AppTheme.CLASSIC
        }
        LauncherApp.instance.settingsRepository.setTheme(theme)
        return LauncherApp.instance.getString(R.string.sms_reply_theme_changed)
    }

    private suspend fun processScamProtection(command: String): String {
        val turnOn = smsSwitchValue(command) ?: return LauncherApp.instance.getString(R.string.sms_reply_scam_usage)
        LauncherApp.instance.settingsRepository.updateSettings { it.copy(scamProtectionEnabled = turnOn) }
        return if (turnOn) LauncherApp.instance.getString(R.string.sms_reply_scam_on) else LauncherApp.instance.getString(R.string.sms_reply_scam_off)
    }

    /**
     * The fall detector: on, off, or how long she gets to say she is all right.
     *
     * The seconds are here because the owner asked for them to be adjustable from the caregiver
     * side rather than fixed: thirty is a guess, and whether it is too short for her to reach a
     * dome or so long that a real fall waits too much is something only her sons will find out.
     * The command is the only way to change it without taking the phone off her.
     */
    private suspend fun processFall(context: Context, body: String): String {
        val argument = body.substringAfter("#VAL", "").trim().substringBefore(" ").trim()
        val repository = LauncherApp.instance.settingsRepository

        val seconds = argument.toIntOrNull()
        if (seconds != null) {
            if (seconds !in 10..300) return context.getString(R.string.sms_reply_fall_usage)
            repository.setFallCountdownSeconds(seconds)
            return context.getString(R.string.sms_reply_fall_seconds, seconds)
        }

        val turnOn = smsSwitchValue(body) ?: return context.getString(R.string.sms_reply_fall_usage)
        repository.setFallDetection(turnOn)
        val service = Intent(context, FallDetectionService::class.java)
        if (!turnOn) {
            context.stopService(service)
            return context.getString(R.string.sms_reply_fall_off)
        }
        if (!PermissionUtils.hasFallDetectionPermissions(context)) {
            repository.setFallDetection(false)
            return context.getString(R.string.sms_reply_fall_no_perm)
        }
        return try {
            context.startForegroundService(service)
            context.getString(R.string.sms_reply_fall_on)
        } catch (e: Exception) {
            repository.setFallDetection(false)
            Log.w("SmsReceiver", "fall detector would not start", e)
            context.getString(R.string.sms_reply_fall_error)
        }
    }

    /**
     * Where the phone is allowed to stop ringing: the church.
     *
     * Her sons set the circle once -- by coordinates, or with HIER while the phone is standing in
     * it -- and after that the phone looks after itself, dropping to vibration when it is inside
     * and ringing again when it leaves. This exists because the volume guard took the ringer away
     * from her, and nobody is going to text from a pew.
     */
    private suspend fun processChurch(context: Context, body: String): String {
        val repository = LauncherApp.instance.settingsRepository
        val parts = body.substringAfter("#KERK", "").trim()
            .split(" ", ",", ";").map { it.trim() }.filter { it.isNotEmpty() }
        val first = parts.firstOrNull()?.uppercase(Locale.ROOT)
            ?: return context.getString(R.string.sms_reply_church_usage)

        if (first == "UIT") {
            repository.clearQuietZone()
            QuietZone.evaluate(context)
            return context.getString(R.string.sms_reply_church_off)
        }

        val (latitude, longitude, radiusAt) = if (first == "HIER") {
            val fix = PhoneState.lastKnownLocation(context)
                ?: return context.getString(R.string.sms_reply_church_no_fix)
            Triple(fix.latitude, fix.longitude, 1)
        } else {
            val latitude = parts.getOrNull(0)?.toDoubleOrNull()
            val longitude = parts.getOrNull(1)?.toDoubleOrNull()
            if (latitude == null || longitude == null ||
                latitude !in -90.0..90.0 || longitude !in -180.0..180.0
            ) return context.getString(R.string.sms_reply_church_usage)
            Triple(latitude, longitude, 2)
        }

        val radius = parts.getOrNull(radiusAt)?.toIntOrNull() ?: QuietZone.DEFAULT_RADIUS_M
        repository.setQuietZone(latitude, longitude, radius)
        QuietZone.evaluate(context)
        return context.getString(R.string.sms_reply_church_set, radius)
    }

    private suspend fun processBlockNumber(body: String): String {
        val number = body.substringAfter("#BLOKKEER").trim().replace(" ", "")
        if (number.isEmpty()) return LauncherApp.instance.getString(R.string.sms_reply_block_usage)
        LauncherApp.instance.database.blockedDao().insert(BlockedNumber(phoneNumber = number))
        return LauncherApp.instance.getString(R.string.sms_reply_block_ok, number)
    }

    private fun processRadioStop(context: Context): String {
        context.stopService(Intent(context, RadioService::class.java))
        return context.getString(R.string.sms_reply_radio_stopped)
    }

    private fun processLastCall(context: Context): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return context.getString(R.string.sms_reply_call_log_no_perm)
        val cursor = context.contentResolver.query(CallLog.Calls.CONTENT_URI, null, null, null, CallLog.Calls.DATE + " DESC")
        cursor?.use {
            if (it.moveToFirst()) {
                val number = it.getString(it.getColumnIndexOrThrow(CallLog.Calls.NUMBER))
                val name = it.getString(it.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)) ?: context.getString(R.string.sms_unknown_sender)
                val type = it.getInt(it.getColumnIndexOrThrow(CallLog.Calls.TYPE))
                val typeStr = when(type) {
                    CallLog.Calls.INCOMING_TYPE -> context.getString(R.string.sms_reply_call_incoming)
                    CallLog.Calls.OUTGOING_TYPE -> context.getString(R.string.sms_reply_call_outgoing)
                    CallLog.Calls.MISSED_TYPE -> context.getString(R.string.sms_reply_call_missed)
                    else -> context.getString(R.string.sms_unknown_sender)
                }
                return context.getString(R.string.sms_reply_last_call, name, number, typeStr)
            }
        }
        return context.getString(R.string.sms_reply_no_calls)
    }

    private fun processForceSos(context: Context): String {
        context.startService(Intent(context, SOSService::class.java))
        return context.getString(R.string.sms_reply_sos_forced)
    }

    private fun processRestart(context: Context): String {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        context.startActivity(intent)
        // Optioneel: Na korte delay proces killen voor echt schone lei
        Handler(Looper.getMainLooper()).postDelayed({
            android.os.Process.killProcess(android.os.Process.myPid())
        }, 1000)
        return context.getString(R.string.sms_reply_restart_ok)
    }

    private fun processAgendaToday(context: Context): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return context.getString(R.string.sms_reply_calendar_no_perm)
        val startOfDay = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0) }.timeInMillis
        val endOfDay = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59) }.timeInMillis
        val selection = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
        val selectionArgs = arrayOf(startOfDay.toString(), endOfDay.toString())
        val cursor = context.contentResolver.query(CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART), selection, selectionArgs, CalendarContract.Events.DTSTART + " ASC")
        val events = mutableListOf<String>()
        cursor?.use {
            while (it.moveToNext()) {
                val title = it.getString(0)
                val date = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it.getLong(1)))
                events.add("$date: $title")
            }
        }
        return if (events.isEmpty()) context.getString(R.string.sms_reply_agenda_empty) else context.getString(R.string.sms_reply_agenda_header, events.joinToString("\n").take(140))
    }

    private suspend fun processAlarmsList(): String {
        val alarms = LauncherApp.instance.database.alarmDao().getAllSync()
        val list = alarms.filter { it.enabled }.map { "${it.hour}:${String.format("%02d", it.minute)} (${it.label})" }
        return if (list.isEmpty()) LauncherApp.instance.getString(R.string.sms_reply_alarms_empty) else LauncherApp.instance.getString(R.string.sms_reply_alarms_header, list.joinToString("\n").take(140))
    }

    private fun processAppList(context: Context): String {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { pm.getApplicationLabel(it).toString() }
            .distinct().take(15)
        return context.getString(R.string.sms_reply_apps_header, apps.joinToString(", "))
    }

    private fun processClearNotifications(context: Context): String {
        com.seniorenlauncher.service.NotificationListener.dismissAll()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()
        return context.getString(R.string.sms_reply_notifications_cleared)
    }

    private fun processOpenApp(context: Context, body: String): String {
        val appName = body.substringAfter("#OPEN").trim()
        if (appName.isEmpty()) return context.getString(R.string.sms_reply_open_usage)
        val pm = context.packageManager
        val pkg = pm.getInstalledApplications(0).find { pm.getApplicationLabel(it).toString().contains(appName, ignoreCase = true) }
        return if (pkg != null) {
            val intent = pm.getLaunchIntentForPackage(pkg.packageName)
            if (intent != null) { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); context.getString(R.string.sms_reply_open_ok, appName) }
            else context.getString(R.string.sms_reply_open_failed)
        } else context.getString(R.string.sms_reply_app_not_found)
    }

    private suspend fun processLocation(context: Context): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return context.getString(R.string.sms_reply_no_perm)
        return withContext(Dispatchers.IO) {
            try {
                val client = LocationServices.getFusedLocationProviderClient(context)
                val lastLoc = Tasks.await(client.lastLocation, 5, TimeUnit.SECONDS)
                
                val finalLoc = if (lastLoc != null && (System.currentTimeMillis() - lastLoc.time) < 120000) {
                    lastLoc
                } else {
                    // Forceer een nieuwe locatie als de oude te oud is (> 2 min)
                    Tasks.await(client.getCurrentLocation(com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY, null), 15, TimeUnit.SECONDS)
                }

                if (finalLoc != null) context.getString(R.string.sms_reply_location_ok, "https://www.google.com/maps/search/?api=1&query=${finalLoc.latitude},${finalLoc.longitude}")
                else context.getString(R.string.sms_reply_location_unknown)
            } catch (e: Exception) { context.getString(R.string.sms_reply_location_error, e.message ?: "") }
        }
    }

    private suspend fun processStepsStatus(): String {
        val settings = LauncherApp.instance.settingsRepository.settingsFlow.first()
        val steps = settings.stepsToday
        val km = String.format("%.1f", steps * 0.00075)
        return LauncherApp.instance.getString(R.string.sms_reply_steps_today, steps, km)
    }

    private fun processPopupMessage(context: Context, body: String): String {
        val msg = body.substringAfter(" ", "").trim()
        if (msg.isEmpty()) return context.getString(R.string.sms_reply_message_usage)
        context.startActivity(Intent(context, MainActivity::class.java).apply { 
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("NAVIGATE_TO", "alarm_trigger"); putExtra("ALARM_LABEL", msg); putExtra("isAgendaEvent", true); putExtra("agendaTitle", context.getString(R.string.remote_admin_message_title))
        })
        return context.getString(R.string.sms_reply_message_sent)
    }

    private fun processPing(context: Context): String {
        context.startActivity(Intent(context, MainActivity::class.java).apply { 
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("NAVIGATE_TO", "alarm_trigger"); putExtra("ALARM_LABEL", context.getString(R.string.sms_reply_ping_label)); putExtra("isAgendaEvent", true); putExtra("agendaTitle", context.getString(R.string.sms_reply_ping_title))
        })
        return context.getString(R.string.sms_reply_ping_started)
    }

    /**
     * The doorbell: a text whose only job is to get the phone onto the relay.
     *
     * This is the whole of the transport design in one command. The phone holds no socket open --
     * a connection kept alive around the clock costs battery on a phone whose owner cannot be
     * relied on to put it back on the charger -- so a caregiver who wants it now sends this, from
     * his own phone, and everything after that happens over the socket. No gateway, no account, no
     * third party.
     *
     * On its own it is never answered. Among other commands its line says the phone heard, which is
     * the only thing it can honestly say; whether the relay was reachable is something the
     * caregiver's own app will see, or not see, within a few seconds.
     */
    private fun processDoorbell(context: Context): String {
        if (!RemoteConfig.isConfigured(context)) {
            return context.getString(R.string.sms_reply_socket_unconfigured)
        }
        RemoteWorker.ringDoorbell(context)
        return context.getString(R.string.sms_reply_socket_started)
    }

    private suspend fun processLockSettings(body: String): String {
        val lock = smsSwitchValue(body) ?: return LauncherApp.instance.getString(R.string.sms_reply_lock_usage)
        LauncherApp.instance.settingsRepository.setSettingsLocked(lock)
        return if (lock) LauncherApp.instance.getString(R.string.sms_reply_lock_on) else LauncherApp.instance.getString(R.string.sms_reply_lock_off)
    }

    private suspend fun processChangePin(body: String): String {
        val newPin = smsSettingsPin(body) ?: return LauncherApp.instance.getString(R.string.sms_reply_pin_usage)
        LauncherApp.instance.settingsRepository.setPinCode(newPin)
        return LauncherApp.instance.getString(R.string.sms_reply_pin_changed)
    }

    private suspend fun processStock(body: String): String {
        val parts = body.split(" ").filter { it.isNotBlank() }
        if (parts.size < 3) return LauncherApp.instance.getString(R.string.sms_reply_stock_usage)
        val dao = LauncherApp.instance.database.medicationDao()
        val med = dao.getAllSync().find { it.name.contains(parts[1], ignoreCase = true) }
        return if (med != null) { dao.update(med.copy(stockCount = parts[2].toIntOrNull() ?: 0)); LauncherApp.instance.getString(R.string.sms_reply_stock_updated) }
        else LauncherApp.instance.getString(R.string.sms_reply_not_found)
    }

    private suspend fun processAlarm(context: Context, body: String): String {
        val regex = Regex("#WEKKER\\s+(\\d{1,2})[:.,\\s]+(\\d{1,2})(?:\\s+(.*))?", RegexOption.IGNORE_CASE)
        val m = regex.find(body) ?: return context.getString(R.string.sms_reply_alarm_usage)
        val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt(); val l = m.groupValues[3].ifBlank { context.getString(R.string.alarm_default_label) }
        if (h in 0..23 && min in 0..59) {
            val alarm = AlarmEntry(hour = h, minute = min, label = l, daysOfWeek = "1,2,3,4,5,6,7")
            val id = LauncherApp.instance.database.alarmDao().insert(alarm)
            AlarmScheduler.scheduleAlarm(context, alarm.copy(id = id))
            return context.getString(R.string.sms_reply_alarm_set, h, min)
        }
        return context.getString(R.string.sms_reply_time_error)
    }

    private suspend fun processMedication(context: Context, body: String): String {
        val regex = Regex("#MEDICIJN\\s+(\\d{1,2})[:.,\\s]+(\\d{1,2})\\s+([^\\s]+)(?:\\s+(.*))?", RegexOption.IGNORE_CASE)
        val m = regex.find(body) ?: return context.getString(R.string.sms_reply_med_usage)
        val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt(); val n = m.groupValues[3]; val d = m.groupValues[4].ifBlank { context.getString(R.string.sms_reply_med_default_dose) }
        if (h in 0..23 && min in 0..59) {
            val med = Medication(name = n, dose = d, times = String.format("%02d:%02d", h, min), stockCount = 30)
            val id = LauncherApp.instance.database.medicationDao().insert(med)
            MedicationAlarmScheduler.scheduleAlarms(context, med.copy(id = id))
            return context.getString(R.string.sms_reply_med_added)
        }
        return context.getString(R.string.sms_reply_time_error)
    }

    private suspend fun processCalendar(context: Context, body: String): String {
        val regex = Regex("#AGENDA\\s+(\\d{1,2})[-/.,\\s]+(\\d{1,2})\\s+(\\d{1,2})[:.,\\s]+(\\d{1,2})\\s+(.*)", RegexOption.IGNORE_CASE)
        val m = regex.find(body) ?: return context.getString(R.string.sms_reply_calendar_usage)
        val d = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt() - 1; val h = m.groupValues[3].toInt(); val mi = m.groupValues[4].toInt(); val t = m.groupValues[5]
        return try {
            val cal = Calendar.getInstance().apply { set(Calendar.MONTH, mo); set(Calendar.DAY_OF_MONTH, d); set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, mi); set(Calendar.SECOND, 0) }
            if (cal.timeInMillis < System.currentTimeMillis()) cal.add(Calendar.YEAR, 1)
            val v = ContentValues().apply { put(CalendarContract.Events.DTSTART, cal.timeInMillis); put(CalendarContract.Events.DTEND, cal.timeInMillis + 3600000); put(CalendarContract.Events.TITLE, t); put(CalendarContract.Events.CALENDAR_ID, getPrimaryCalendarId(context)); put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id) }
            context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)
            context.getString(R.string.sms_reply_calendar_added, t)
        } catch (e: Exception) { context.getString(R.string.sms_reply_calendar_error) }
    }

    private fun getPrimaryCalendarId(context: Context): Long {
        var firstId = 1L
        try {
            val projection = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY)
            context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
                    val priIdx = cursor.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
                    firstId = cursor.getLong(idIdx)
                    do {
                        val id = cursor.getLong(idIdx)
                        if (priIdx != -1 && cursor.getInt(priIdx) == 1) return id
                    } while (cursor.moveToNext())
                }
            }
        } catch (e: Exception) { }
        return firstId
    }

    private fun sendHelpMessages(context: Context, address: String) {
        val msg1 = context.getString(R.string.sms_help_codes_1)
        val msg2 = context.getString(R.string.sms_help_codes_2)
        val msg3 = context.getString(R.string.sms_help_codes_3)
        val msg4 = context.getString(R.string.sms_help_codes_4)
        sendReply(context, address, msg1); sendReply(context, address, msg2); sendReply(context, address, msg3); sendReply(context, address, msg4)
    }

    private fun sendReply(context: Context, address: String, message: String) {
        try {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getSystemService(SmsManager::class.java) else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(message)
            if (parts.size > 1) smsManager.sendMultipartTextMessage(address, null, parts, null, null)
            else smsManager.sendTextMessage(address, null, message, null, null)
        } catch (e: Exception) { Log.e("SmsReceiver", "Reply failed") }
    }

    private fun saveMessageToInbox(context: Context, address: String, body: String, date: Long) {
        val v = ContentValues().apply { put(Telephony.Sms.ADDRESS, address); put(Telephony.Sms.BODY, body); put(Telephony.Sms.DATE, date); put(Telephony.Sms.READ, 0); put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX) }
        try { context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, v) } catch (e: Exception) {}
    }

    private fun showNotification(context: Context, address: String, body: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val intent = Intent(context, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP; putExtra("NAVIGATE_TO", "sms"); putExtra("SMS_ADDRESS", address) }
        val pi = PendingIntent.getActivity(context, address.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(context, LauncherApp.CH_SMS).setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle(address).setContentText(body).setPriority(NotificationCompat.PRIORITY_MAX).setAutoCancel(true).setContentIntent(pi)
        nm.notify(address.hashCode(), builder.build())
    }

    companion object {

        /**
         * What every SMS answer opens with. Pinned by the caregiver app's parser and by
         * SharedLegacyContractTest, so it belongs to the SMS transport alone: the relay carries the
         * bare answer, because a socket frame already says who it is from.
         */
        private const val REPLY_PREFIX = "Sionro Remote:\n"

        /**
         * Carry out the commands in [body] on behalf of [sender], without sending anything back.
         *
         * For the relay. [sender] is used only by the commands that need to know who asked --
         * `#BEL_TERUG` calls him back -- so it must be a number when one is known. Authorisation
         * happened at the relay handshake; this does not repeat it.
         */
        suspend fun runRemoteCommands(context: Context, body: String, sender: String): String? =
            SmsReceiver().dispatch(context, body, sender, overRelay = true)
    }
}
