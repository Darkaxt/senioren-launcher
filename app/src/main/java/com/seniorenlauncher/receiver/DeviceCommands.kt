package com.seniorenlauncher.receiver

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.Settings
import android.telephony.TelephonyManager
import com.seniorenlauncher.service.VolumeGuard
import androidx.core.content.ContextCompat
import com.seniorenlauncher.MainActivity
import com.seniorenlauncher.R
import java.util.*

/**
 * The caregivers' commands about the phone itself: sound, light, screen, connections and how it is
 * doing. [SmsReceiver] decides who may give them; each returns the line that is sent back.
 */
internal object DeviceCommands {

    fun wifi(context: Context, command: String): String {
        val turnOn = smsSwitchValue(command) ?: return context.getString(R.string.sms_reply_wifi_usage)
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val accepted = wifiManager.setWifiEnabled(turnOn)
            if (!accepted) context.getString(R.string.sms_reply_wifi_denied)
            else if (turnOn) context.getString(R.string.sms_reply_wifi_on) else context.getString(R.string.sms_reply_wifi_off)
        } catch (e: Exception) { context.getString(R.string.sms_reply_wifi_error) }
    }

    fun bluetooth(context: Context, command: String): String {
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
    fun silentMode(context: Context, command: String): String {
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

    fun privacyStatus(context: Context): String {
        val gps = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val sms = ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        val call = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val ok = context.getString(R.string.sms_reply_perm_ok)
        val no = context.getString(R.string.sms_reply_perm_no)
        return context.getString(R.string.sms_reply_privacy_status, if (gps) ok else no, if (sms) ok else no, if (call) ok else no)
    }

    fun screenTimeout(context: Context, body: String): String {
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

    fun networkInfo(context: Context): String {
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

    fun mediaVolume(context: Context, body: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try {
            val input = body.split(" ").getOrNull(1)?.toInt()?.coerceIn(0, 10) ?: 10
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            VolumeGuard.pin(context, AudioManager.STREAM_MUSIC, input * max / 10)
            return context.getString(R.string.sms_reply_media_vol_ok, input)
        } catch (e: Exception) { return context.getString(R.string.sms_reply_media_vol_error) }
    }

    fun flashlight(context: Context, command: String): String {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull() ?: return context.getString(R.string.sms_reply_no_flashlight)
            val turnOn = (command.contains("AAN") || command.contains("ON")) && !command.contains("UIT") && !command.contains("OFF")
            cameraManager.setTorchMode(cameraId, turnOn)
            if (turnOn) context.getString(R.string.sms_reply_flashlight_on) else context.getString(R.string.sms_reply_flashlight_off)
        } catch (e: Exception) { context.getString(R.string.sms_reply_flashlight_error) }
    }

    fun flashlightAuto(context: Context, body: String): String {
        val min = body.split(" ").getOrNull(1)?.toLongOrNull()?.coerceIn(1, 30) ?: 5
        DeviceCommands.flashlight(context, "#LAMP AAN")
        Handler(Looper.getMainLooper()).postDelayed({
            DeviceCommands.flashlight(context, "#LAMP UIT")
        }, min * 60 * 1000L)
        return context.getString(R.string.sms_reply_flashlight_auto_ok, min)
    }

    fun flashlightBlink(context: Context): String {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = cameraManager.cameraIdList.firstOrNull() ?: return context.getString(R.string.sms_reply_no_flashlight)
        val handler = Handler(Looper.getMainLooper())
        for (i in 0..19) {
            handler.postDelayed({ try { cameraManager.setTorchMode(cameraId, i % 2 == 0) } catch (e: Exception) {} }, i * 300L)
        }
        return context.getString(R.string.sms_reply_flashlight_blink)
    }

    fun infoPlus(context: Context): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batt = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val stat = StatFs(context.filesDir.absolutePath)
        val freeMB = (stat.availableBlocksLong * stat.blockSizeLong) / (1024 * 1024)
        return context.getString(R.string.sms_reply_info_plus, batt, freeMB, Build.VERSION.RELEASE)
    }

    fun systemCommand(context: Context, command: String): String {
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

    fun status(context: Context): String {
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

    fun brightness(context: Context, body: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(context)) return context.getString(R.string.sms_reply_no_write_settings)
        try {
            val input = body.split(" ").getOrNull(1)?.toInt()?.coerceIn(1, 10) ?: 10
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (input * 25.5).toInt())
            return context.getString(R.string.sms_reply_brightness_ok, input)
        } catch (e: Exception) { return context.getString(R.string.sms_reply_brightness_error) }
    }

    fun volume(context: Context, body: String): String {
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
}
