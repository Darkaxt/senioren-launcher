package com.seniorenlauncher.receiver

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.location.Location
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.CallLog
import android.provider.CalendarContract
import android.provider.Settings
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Log
import com.seniorenlauncher.service.FallDetectionService
import com.seniorenlauncher.remote.PhoneState
import com.seniorenlauncher.service.QuietZone
import com.seniorenlauncher.service.VolumeGuard
import com.seniorenlauncher.util.PermissionUtils
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.tasks.Tasks
import com.seniorenlauncher.BuildConfig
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
        val dao = LauncherApp.instance.database.contactDao()
        val sosContacts = dao.getSosContactsSync()

        if (!isAuthorized(context, sender, sosContacts)) {
            Log.w("SmsReceiver", "Onbevoegd afstandscommando geweigerd")
            return
        }

        val answer = dispatch(context, body, sender) ?: return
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
    private suspend fun dispatch(context: Context, body: String, sender: String): String? {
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
                cmdUpper.contains("LAUN_GELUID") || cmdUpper.contains("LAUN_ZOEK") -> results.add(processSystemCommand(context, cmdUpper))
                cmdUpper.startsWith("#SOCKET") -> results.add(processDoorbell(context))
                cmdUpper.startsWith("#WAAR") -> results.add(processLocation(context))
                cmdUpper.startsWith("#SPEAKER") -> {
                    SeniorInCallService.setForceSpeaker(true)
                    results.add(context.getString(R.string.sms_reply_speaker_on))
                }
                cmdUpper.startsWith("#WIFI") -> results.add(processWifi(context, cmdUpper))
                cmdUpper.startsWith("#BT") || cmdUpper.startsWith("#BLUETOOTH") -> results.add(processBluetooth(context, cmdUpper))
                cmdUpper.startsWith("#STIL") -> results.add(processSilentMode(context, cmdUpper))
                cmdUpper.startsWith("#BEL_TERUG") -> results.add(processCallMeBack(context, sender))
                cmdUpper.startsWith("#UPDATE_CHECK") -> results.add(processUpdateCheck(context))
                cmdUpper.startsWith("#PRIVACY") -> results.add(processPrivacyStatus(context))
                cmdUpper.startsWith("#THEMA") -> results.add(processTheme(cmd))
                cmdUpper.startsWith("#APP_LIJST") -> results.add(processAppList(context))
                cmdUpper.startsWith("#VERWIJDER_CONTACT") -> results.add(processDeleteContact(cmd))
                cmdUpper.startsWith("#NOTIFICATIES_WEG") -> results.add(processClearNotifications(context))
                cmdUpper.startsWith("#INFO_PLUS") -> results.add(processInfoPlus(context))
                cmdUpper.startsWith("#VEILIG") -> results.add(processScamProtection(cmdUpper))
                cmdUpper.startsWith("#BLOKKEER") -> results.add(processBlockNumber(cmd))
                cmdUpper.startsWith("#SCHERM_TIJD") -> results.add(processScreenTimeout(context, cmd))
                cmdUpper.startsWith("#LAATSTE_OPROEP") -> results.add(processLastCall(context))
                cmdUpper.startsWith("#SOS_NU") -> results.add(processForceSos(context))
                cmdUpper.startsWith("#VAL") -> results.add(processFall(context, cmd))
                cmdUpper.startsWith("#KERK") -> results.add(processChurch(context, cmd))
                cmdUpper.startsWith("#RESTART") -> results.add(processRestart(context))
                cmdUpper.startsWith("#AGENDA_VANDAAG") -> results.add(processAgendaToday(context))
                cmdUpper.startsWith("#WEKKERS_LIJST") -> results.add(processAlarmsList())
                cmdUpper.startsWith("#VOLUME_MEDIA") -> results.add(processMediaVolume(context, cmd))
                cmdUpper.startsWith("#NETWERK") -> results.add(processNetworkInfo(context))
                cmdUpper.startsWith("#RADIO_STOP") -> results.add(processRadioStop(context))
                cmdUpper.startsWith("#OPEN") -> results.add(processOpenApp(context, cmd))
                cmdUpper.startsWith("#WEKKER") -> results.add(processAlarm(context, cmd))
                cmdUpper.startsWith("#MEDICIJN") -> results.add(processMedication(context, cmd))
                cmdUpper.startsWith("#VOORRAAD") -> results.add(processStock(cmd))
                cmdUpper.startsWith("#AGENDA") -> results.add(processCalendar(context, cmd))
                cmdUpper.startsWith("#STATUS") -> results.add(processStatus(context))
                cmdUpper.startsWith("#STAPPEN") -> results.add(processStepsStatus())
                cmdUpper.startsWith("#BERICHT") -> results.add(processPopupMessage(context, cmd))
                cmdUpper.startsWith("#PING") -> results.add(processPing(context))
                cmdUpper.startsWith("#FLASH") || cmdUpper.startsWith("#FLASHLIGHT") -> results.add(processFlashlight(context, cmdUpper))
                cmdUpper.startsWith("#CONTACT") -> results.add(processAddContact(context, cmd))
                cmdUpper.startsWith("#HELDER") -> results.add(processBrightness(context, cmd))
                cmdUpper.startsWith("#VOLUME") -> results.add(processVolume(context, cmd))
                cmdUpper.startsWith("#SLOT") -> results.add(processLockSettings(cmd))
                cmdUpper.startsWith("#PIN") -> results.add(processChangePin(cmd))
                cmdUpper.startsWith("#LAMP_AUTO") -> results.add(processFlashlightAuto(context, cmdUpper))
                cmdUpper.startsWith("#LAMP") -> results.add(processFlashlight(context, cmdUpper))
                cmdUpper.startsWith("#KNIPPER") -> results.add(processFlashlightBlink(context))
                cmdUpper.startsWith("#HULP") || cmdUpper.startsWith("#HELP") -> {
                    sendHelpMessages(context, sender)
                    results.add(context.getString(R.string.sms_reply_help_sent))
                }
            }
        }

        return results.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun isAuthorized(context: Context, sender: String, sosContacts: List<QuickContact>): Boolean {
        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val country = runCatching { telephony?.simCountryIso }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: runCatching { telephony?.networkCountryIso }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: Locale.getDefault().country
        return isAuthorizedSmsSender(sender, sosContacts.map { it.phoneNumber }, country) { number, region ->
            runCatching { PhoneNumberUtils.formatNumberToE164(number, region) }.getOrNull()
        }
    }

    private fun processWifi(context: Context, command: String): String {
        val turnOn = smsSwitchValue(command) ?: return context.getString(R.string.sms_reply_wifi_usage)
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val accepted = wifiManager.setWifiEnabled(turnOn)
            if (!accepted) context.getString(R.string.sms_reply_wifi_denied)
            else if (turnOn) context.getString(R.string.sms_reply_wifi_on) else context.getString(R.string.sms_reply_wifi_off)
        } catch (e: Exception) { context.getString(R.string.sms_reply_wifi_error) }
    }

    private fun processBluetooth(context: Context, command: String): String {
        val turnOn = smsSwitchValue(command) ?: return context.getString(R.string.sms_reply_bt_usage)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return context.getString(R.string.sms_reply_bt_no_perm)
        }
        return try {
            val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val adapter = btManager.adapter ?: return context.getString(R.string.sms_reply_bt_no_adapter)
            @Suppress("DEPRECATION")
            val accepted = if (turnOn) adapter.enable() else adapter.disable()
            if (!accepted) context.getString(R.string.sms_reply_bt_denied)
            else if (turnOn) context.getString(R.string.sms_reply_bt_on) else context.getString(R.string.sms_reply_bt_off)
        } catch (e: Exception) { context.getString(R.string.sms_reply_bt_error) }
    }

    /**
     * Silent, vibration, or back to ringing.
     *
     * Vibration is here because of church: the one occasion the owner named where the phone should
     * stop ringing, and the one way of reaching her that still works when it is not allowed to make
     * a sound. Since the volume guard holds the ringer against her own hands, this command is the
     * only way the phone goes quiet at all, and it is her sons who send it.
     */
    private fun processSilentMode(context: Context, command: String): String {
        val argument = command.dropWhile { !it.isWhitespace() }.trim().uppercase(Locale.ROOT)
        val mode = when {
            argument == "TRIL" || argument == "VIBRA" -> AudioManager.RINGER_MODE_VIBRATE
            else -> when (smsSwitchValue(command)) {
                true -> AudioManager.RINGER_MODE_SILENT
                false -> AudioManager.RINGER_MODE_NORMAL
                null -> return context.getString(R.string.sms_reply_silent_usage)
            }
        }
        return try {
            VolumeGuard.pinRingerMode(context, mode)
            when (mode) {
                AudioManager.RINGER_MODE_VIBRATE -> context.getString(R.string.sms_reply_silent_vibrate)
                AudioManager.RINGER_MODE_SILENT -> context.getString(R.string.sms_reply_silent_on)
                else -> context.getString(R.string.sms_reply_silent_off)
            }
        } catch (e: SecurityException) {
            context.getString(R.string.sms_reply_silent_denied)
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

    private fun processUpdateCheck(context: Context): String {
        if (BuildConfig.DEBUG) return context.getString(R.string.sms_reply_update_debug_disabled)
        CoroutineScope(Dispatchers.Main).launch {
            val manager = com.seniorenlauncher.util.UpdateManager(context)
            val update = manager.checkForUpdates()
            if (update != null) {
                manager.downloadAndInstall(update)
            }
        }
        return context.getString(R.string.sms_reply_update_started)
    }

    private fun processPrivacyStatus(context: Context): String {
        val gps = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val sms = ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        val call = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val ok = context.getString(R.string.sms_reply_perm_ok)
        val no = context.getString(R.string.sms_reply_perm_no)
        return context.getString(R.string.sms_reply_privacy_status, if (gps) ok else no, if (sms) ok else no, if (call) ok else no)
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

    private fun processScreenTimeout(context: Context, body: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(context)) return context.getString(R.string.sms_reply_no_write_settings)
        val time = when {
            body.contains("1") -> 30000
            body.contains("2") -> 60000
            body.contains("5") -> 300000
            body.contains("MAX") -> 1800000
            else -> 60000
        }
        return try {
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, time)
            context.getString(R.string.sms_reply_screen_timeout_ok)
        } catch (e: Exception) { context.getString(R.string.sms_reply_screen_timeout_error) }
    }

    private fun processNetworkInfo(context: Context): String {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val provider = tm.networkOperatorName ?: context.getString(R.string.sms_unknown_sender)
        val networkType = try {
            @Suppress("DEPRECATION")
            tm.networkType
        } catch (e: SecurityException) {
            TelephonyManager.NETWORK_TYPE_UNKNOWN
        }
        val type = when (networkType) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G"
            TelephonyManager.NETWORK_TYPE_LTE -> "4G"
            TelephonyManager.NETWORK_TYPE_HSPA -> "3G"
            else -> context.getString(R.string.sms_reply_network_unknown_type)
        }
        return context.getString(R.string.sms_reply_network_info, provider, type)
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

    private fun processMediaVolume(context: Context, body: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try {
            val input = body.split(" ").getOrNull(1)?.toInt()?.coerceIn(0, 10) ?: 10
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            VolumeGuard.pin(context, AudioManager.STREAM_MUSIC, input * max / 10)
            return context.getString(R.string.sms_reply_media_vol_ok, input)
        } catch (e: Exception) { return context.getString(R.string.sms_reply_media_vol_error) }
    }

    private fun processFlashlightAuto(context: Context, body: String): String {
        val min = body.split(" ").getOrNull(1)?.toLongOrNull()?.coerceIn(1, 30) ?: 5
        processFlashlight(context, "#LAMP AAN")
        Handler(Looper.getMainLooper()).postDelayed({
            processFlashlight(context, "#LAMP UIT")
        }, min * 60 * 1000L)
        return context.getString(R.string.sms_reply_flashlight_auto_ok, min)
    }

    private fun processAppList(context: Context): String {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
            .map { pm.getApplicationLabel(it).toString() }
            .distinct().take(15)
        return context.getString(R.string.sms_reply_apps_header, apps.joinToString(", "))
    }

    private suspend fun processDeleteContact(body: String): String {
        val name = body.substringAfter("VERWIJDER_CONTACT").trim()
        val dao = LauncherApp.instance.database.contactDao()
        val all = dao.getAllSync()
        val contact = all.find { it.name.contains(name, ignoreCase = true) }
        return if (contact != null) {
            dao.delete(contact)
            LauncherApp.instance.getString(R.string.sms_reply_contact_deleted, name)
        } else LauncherApp.instance.getString(R.string.sms_reply_contact_not_found)
    }

    private fun processClearNotifications(context: Context): String {
        com.seniorenlauncher.service.NotificationListener.dismissAll()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancelAll()
        return context.getString(R.string.sms_reply_notifications_cleared)
    }

    private fun processInfoPlus(context: Context): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batt = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val stat = StatFs(context.filesDir.absolutePath)
        val freeMB = (stat.availableBlocksLong * stat.blockSizeLong) / (1024 * 1024)
        return context.getString(R.string.sms_reply_info_plus, batt, freeMB, Build.VERSION.RELEASE)
    }

    private fun processSystemCommand(context: Context, command: String): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.isNotificationPolicyAccessGranted) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        val streams = listOf(AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM, AudioManager.STREAM_MUSIC, AudioManager.STREAM_ALARM)
        for (s in streams) { try { audioManager.setStreamVolume(s, audioManager.getStreamMaxVolume(s), 0) } catch (e: Exception) {} }
        if (command.contains("LAUN_ZOEK")) {
            context.startActivity(Intent(context, MainActivity::class.java).apply { 
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra("NAVIGATE_TO", "alarm_trigger"); putExtra("ALARM_LABEL", context.getString(R.string.remote_find_phone_label)) 
            })
            return context.getString(R.string.sms_reply_find_started)
        }
        return context.getString(R.string.sms_reply_volume_max)
    }

    private fun processFlashlight(context: Context, command: String): String {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull() ?: return context.getString(R.string.sms_reply_no_flashlight)
            val turnOn = (command.contains("AAN") || command.contains("ON")) && !command.contains("UIT") && !command.contains("OFF")
            cameraManager.setTorchMode(cameraId, turnOn)
            if (turnOn) context.getString(R.string.sms_reply_flashlight_on) else context.getString(R.string.sms_reply_flashlight_off)
        } catch (e: Exception) { context.getString(R.string.sms_reply_flashlight_error) }
    }

    private fun processFlashlightBlink(context: Context): String {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = cameraManager.cameraIdList.firstOrNull() ?: return context.getString(R.string.sms_reply_no_flashlight)
        val handler = Handler(Looper.getMainLooper())
        for (i in 0..19) {
            handler.postDelayed({ try { cameraManager.setTorchMode(cameraId, i % 2 == 0) } catch (e: Exception) {} }, i * 300L)
        }
        return context.getString(R.string.sms_reply_flashlight_blink)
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

    private fun processStatus(context: Context): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        
        val dnd = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            when(nm.currentInterruptionFilter) {
                NotificationManager.INTERRUPTION_FILTER_ALL -> "OFF"
                NotificationManager.INTERRUPTION_FILTER_NONE -> "ON (Silent)"
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "PRIORITY"
                else -> "UNKNOWN"
            }
        } else "N/A"

        return legacyStatusReply(
            battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            ringerVolume = am.getStreamVolume(AudioManager.STREAM_RING),
            silent = am.ringerMode != AudioManager.RINGER_MODE_NORMAL,
            dnd = dnd,
        )
    }

    private suspend fun processStepsStatus(): String {
        val settings = LauncherApp.instance.settingsRepository.settingsFlow.first()
        val steps = settings.stepsToday
        val km = String.format("%.1f", steps * 0.00075)
        return LauncherApp.instance.getString(R.string.sms_reply_steps_today, steps, km)
    }

    private fun processBrightness(context: Context, body: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(context)) return context.getString(R.string.sms_reply_no_write_settings)
        try {
            val input = body.split(" ").getOrNull(1)?.toInt()?.coerceIn(1, 10) ?: 10
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (input * 25.5).toInt())
            return context.getString(R.string.sms_reply_brightness_ok, input)
        } catch (e: Exception) { return context.getString(R.string.sms_reply_brightness_error) }
    }

    private fun processVolume(context: Context, body: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try {
            val input = body.split(" ").getOrNull(1)?.toInt()?.coerceIn(0, 10) ?: 10
            // Through the guard, so this becomes the level it holds rather than one more change
            // for it to undo.
            VolumeGuard.pin(context, AudioManager.STREAM_RING, input * am.getStreamMaxVolume(AudioManager.STREAM_RING) / 10)
            VolumeGuard.pin(context, AudioManager.STREAM_NOTIFICATION, input * am.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION) / 10)
            return context.getString(R.string.sms_reply_volume_ok, input)
        } catch (e: Exception) { return context.getString(R.string.sms_reply_volume_error) }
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
     * third party: the text comes from a number already in her contacts and is already authorised
     * by the time it reaches here.
     *
     * The reply is sent before the visit, not after. It says the phone heard, which is the only
     * thing it can honestly say at this point; whether the relay was reachable is something the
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

    private suspend fun processAddContact(context: Context, body: String): String {
        val parts = body.split(" ").filter { it.isNotBlank() }
        if (parts.size < 3) return context.getString(R.string.sms_reply_contact_usage)
        LauncherApp.instance.database.contactDao().insert(QuickContact(name = parts[1], phoneNumber = parts[2], isSosContact = false))
        return context.getString(R.string.sms_reply_contact_added)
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
            SmsReceiver().dispatch(context, body, sender)
    }
}
