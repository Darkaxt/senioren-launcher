package com.seniorenlauncher.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.seniorenlauncher.R

/**
 * The ringing of a phone call, for as long as it rings.
 *
 * The manifest tells telecom that this app rings by itself, so nothing else does. That is worth
 * keeping: telecom falls silent when a volume key is pressed, and she presses everything. It used
 * to be done by the call screen, which played the tune once: four seconds of ringing, most of it
 * under the caller's name, and then nothing while the caller went on waiting.
 *
 * On vibration the phone vibrates instead. It looks again twice a second, because a caregiver can
 * change the mode while it rings, and because a tune that is gone or will not play must be replaced
 * by one that does.
 *
 * Main thread only.
 */
object CallRinger {
    private const val TAG = "CallRinger"
    private const val CHECK_MS = 500L

    private val main = Handler(Looper.getMainLooper())
    private val check = Runnable { keepRinging() }

    /** Set for as long as the phone has to ring, whatever comes out of it. */
    private var context: Context? = null
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var tunes = emptyList<Uri>()
    private var nextTune = 0

    fun start(context: Context) {
        if (this.context != null) return
        val app = context.applicationContext
        this.context = app
        tunes = listOfNotNull(
            // An old telephone bell, made as loud as a file can be and strongest where old ears still
            // hear. Part of the app, so no setting, permission or lost file can take it away.
            Uri.parse("android.resource://${app.packageName}/${R.raw.phone_bell}"),
            runCatching { RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_RINGTONE) }.getOrNull(),
            runCatching { RingtoneManager.getValidRingtoneUri(app) }.getOrNull(),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
        ).distinct()
        nextTune = 0
        Log.i(TAG, "ringing")
        keepRinging()
    }

    fun stop() {
        if (context == null) return
        context = null
        main.removeCallbacks(check)
        stopTune()
        stopVibrating()
        Log.i(TAG, "stopped")
    }

    private fun keepRinging() {
        val app = context ?: return
        val mode = app.getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        if (mode != AudioManager.RINGER_MODE_NORMAL) {
            stopTune()
            nextTune = 0
        }
        if (mode != AudioManager.RINGER_MODE_VIBRATE) stopVibrating()
        when (mode) {
            AudioManager.RINGER_MODE_NORMAL -> if (!isSounding()) playTune(app)
            AudioManager.RINGER_MODE_VIBRATE -> if (vibrator == null) vibrate(app)
        }
        main.postDelayed(check, CHECK_MS)
    }

    private fun isSounding() = runCatching { ringtone?.isPlaying }.getOrNull() == true

    /** Go through the tunes until one sounds, at once: the caller's name counts on a first ring. */
    private fun playTune(app: Context) {
        repeat(tunes.size) {
            playNextTune(app)
            if (isSounding()) return
        }
    }

    /** Our bell first; the next one each time the last is found silent. */
    private fun playNextTune(app: Context) {
        stopTune()
        val uri = tunes[nextTune++ % tunes.size]
        runCatching {
            ringtone = RingtoneManager.getRingtone(app, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isLooping = true
                play()
            }
        }.onFailure { Log.w(TAG, "a ringtone could not be played: ${it.javaClass.simpleName}") }
        if (nextTune > 1) Log.w(TAG, "the ringtone was silent; trying number $nextTune")
    }

    private fun stopTune() {
        runCatching { ringtone?.stop() }
        ringtone = null
    }

    private fun stopVibrating() {
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    private fun vibrate(context: Context) {
        val motor = context.getSystemService(Vibrator::class.java) ?: return
        val pattern = VibrationEffect.createWaveform(longArrayOf(0, 1_000, 1_000), 0)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                motor.vibrate(pattern, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_RINGTONE))
            } else {
                motor.vibrate(pattern)
            }
            vibrator = motor
        }.onFailure { Log.w(TAG, "could not vibrate: ${it.javaClass.simpleName}") }
    }
}
