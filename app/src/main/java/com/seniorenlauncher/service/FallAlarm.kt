package com.seniorenlauncher.service

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.MainActivity
import com.seniorenlauncher.R
import com.seniorenlauncher.util.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * The minute between the phone thinking she has fallen and her sons being told.
 *
 * It owns the countdown itself rather than leaving it to whatever is on screen, because what is on
 * screen can change underneath it: the cover can be opened or shut while it runs, and the launcher
 * can be brought forward or pushed behind emporia's cover activity. The countdown has to survive
 * all of that, and so does her chance to call it off.
 *
 * What it does while it counts:
 *
 *  - rings the alarm stream at full volume and vibrates in a long pattern, repeatedly. She hears
 *    poorly; one polite buzz at the start would tell her nothing. The alarm stream and not the
 *    ring stream, so silencing the ringer -- which she does by touching everywhere -- cannot
 *    silence this.
 *  - says the seconds out loud every five, and shows them, because neither channel reaches her
 *    on its own.
 *  - shows the countdown wherever she can actually reach it: on the cover overlay when the cover
 *    is shut, where either dome calls it off, and in the launcher's own dialog when it is open.
 *
 * And at zero it sends the SMS and nothing more. The owner chose that: a false alarm should cost
 * his brother a text message, not a phone call at three in the morning.
 */
object FallAlarm {

    private const val TAG = "FallAlarm"

    /** Long enough for a service that did start to have said so. */
    private const val SERVICE_START_MS = 3_000L

    /** Said out loud at these marks, so she is not counted down to silently. */
    private val SPOKEN_AT = setOf(30, 20, 10, 5, 3, 2, 1)

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    @Volatile
    private var job: Job? = null

    /** Alarms on their way out: counted down or confirmed, but not yet with the service or the network. */
    private val leaving = AtomicInteger()
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var restoreAlarmVolume: Int? = null

    private val _secondsLeft = MutableStateFlow<Int?>(null)

    /** The seconds still on the clock, or null when no fall is being counted down. */
    val secondsLeft: StateFlow<Int?> = _secondsLeft

    val isRunning: Boolean get() = job?.isActive == true

    /** From the first second of the countdown until the message has been handed over. Any thread. */
    val isBusy: Boolean get() = isRunning || leaving.get() > 0

    fun start(context: Context) {
        if (isRunning) return
        val app = context.applicationContext
        job = scope.launch {
            val seconds = runCatching {
                LauncherApp.instance.settingsRepository.settingsFlow.first().fallCountdownSeconds
            }.getOrDefault(30).coerceIn(10, 300)

            _secondsLeft.value = seconds
            // Before our own first word, or the end of the announcement would cut it off.
            CallAnnouncer.cancel(app)
            startNoise(app)
            show(app, seconds)
            Speaker.say(app.getString(R.string.fall_spoken_opening))

            var left = seconds
            while (isActive && left > 0) {
                delay(1_000)
                left--
                _secondsLeft.value = left
                show(app, left)
                if (left in SPOKEN_AT) {
                    Speaker.say(app.getString(R.string.fall_spoken_seconds, left))
                }
            }
            if (!isActive) return@launch
            fire(app, "countdown finished")
        }
    }

    /**
     * Don't wait for the clock: she pressed "tell them now" in the dialog, or a caregiver asked for
     * it. Still only the message, for the same reason the countdown only sends a message.
     */
    fun confirmNow(context: Context) {
        val app = context.applicationContext
        leaving.incrementAndGet() // Before the countdown goes, so that there is no moment without either.
        try {
            job?.cancel()
            job = null
            fire(app, "confirmed")
        } finally {
            leaving.decrementAndGet()
        }
    }

    /** Every way through here ends in one [left]. */
    private fun fire(app: Context, why: String) {
        leaving.incrementAndGet()
        stopNoise(app)
        _secondsLeft.value = null
        CoverOverlay.clearFall()
        Speaker.say(app.getString(R.string.fall_spoken_sending))
        val asked = SystemClock.elapsedRealtime()
        try {
            val started = app.startForegroundService(
                Intent(app, SOSService::class.java).putExtra(SOSService.EXTRA_SMS_ONLY, true)
            )
            if (started == null) sendWithoutService(app) else leftWithService(asked)
        } catch (e: IllegalStateException) {
            // Android refuses services started from the background this way.
            Log.e(TAG, "the SOS service was refused; sending from here", e)
            sendWithoutService(app)
        } catch (e: SecurityException) {
            Log.e(TAG, "the SOS service was forbidden; sending from here", e)
            sendWithoutService(app)
        } catch (e: RuntimeException) {
            // It may have started all the same. Look first, so her family is not told twice.
            Log.e(TAG, "unclear whether the SOS service started", e)
            scope.launch {
                delay(SERVICE_START_MS)
                if (SOSService.lastStartAt < asked) sendWithoutService(app) else left()
            }
        }
        Log.i(TAG, "fall alarm sending the SMS ($why)")
    }

    private fun sendWithoutService(app: Context) {
        scope.launch(Dispatchers.IO) {
            runCatching { SosMessage.send(app, LauncherApp.instance.database.contactDao().getSosContactsSync()) }
                .onFailure { Log.e(TAG, "the fall message could not be sent", it) }
            left()
        }
    }

    /** From its first moment on the service says itself that it is busy. */
    private fun leftWithService(asked: Long) {
        scope.launch {
            while (SOSService.lastStartAt < asked) delay(500) // However late: until then nobody else has it.
            left()
        }
    }

    private fun left() {
        leaving.decrementAndGet()
    }

    /**
     * She is all right. Called by either dome on the cover, by the dialog's own button, and by a
     * caregiver sending the stand-down command.
     */
    fun cancel(context: Context, source: String) {
        if (!isRunning) return
        Log.i(TAG, "fall countdown called off (via $source)")
        val app = context.applicationContext
        // Cancel without joining. This runs on the main thread and the countdown runs on the main
        // dispatcher, so waiting for it here would wait for a thread that is already waiting.
        // Cancellation lands on its next tick, and everything that matters is undone below.
        job?.cancel()
        job = null
        _secondsLeft.value = null
        stopNoise(app)
        CoverOverlay.clearFall()
        Speaker.say(app.getString(R.string.fall_spoken_cancelled))
    }

    private fun show(context: Context, left: Int) {
        if (CoverState.closed.value) {
            // Where her hands are. The launcher's dialog is behind emporia's cover activity and
            // behind our own overlay, so with the cover shut it may as well not exist.
            CoverOverlay.showFall(context, left)
        } else {
            CoverOverlay.clearFall()
            runCatching {
                context.startActivity(
                    Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        putExtra("NAVIGATE_TO", "fall_detected")
                    }
                )
            }
        }
    }

    // ---- the noise ------------------------------------------------------------------------

    private fun startNoise(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            // Through the guard, which otherwise puts the alarm stream straight back where her
            // sons left it -- it cannot tell our shout from her thumb on the key.
            restoreAlarmVolume = VolumeGuard.pinnedVolume(AudioManager.STREAM_ALARM)
                ?: runCatching { am.getStreamVolume(AudioManager.STREAM_ALARM) }.getOrNull()
            runCatching {
                VolumeGuard.pin(context, AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM))
            }
        }

        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(context, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isLooping = true
                play()
            }
        }.onFailure { Log.w(TAG, "no alarm tone available", it) }

        vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        runCatching {
            vibrator?.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 700, 300, 700, 1_000), 0)
            )
        }
    }

    private fun stopNoise(context: Context) {
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        restoreAlarmVolume?.let { previous ->
            runCatching { VolumeGuard.pin(context, AudioManager.STREAM_ALARM, previous) }
        }
        restoreAlarmVolume = null
    }
}
