package com.seniorenlauncher.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * The volume keys do not belong to her.
 *
 * Silencing the phone by pressing everything on it is the failure the owner described first and
 * worries about most: a phone she cannot hear is a phone her sons cannot reach, and she has no way
 * of knowing she has done it. The keys are on the outside of the case, so the flip cover does not
 * protect them, and nothing in Android lets an ordinary app refuse a volume key pressed while
 * another app has focus -- with the cover shut that is emporia's cover activity, not us.
 *
 * So this does not try to block the press. It lets the system do what it likes and puts the volume
 * straight back: it remembers what each guarded stream was last deliberately set to, watches the
 * volume settings, and restores the remembered value whenever something else changes it. She sees
 * the slider move and spring back; the ringer she is left with is the one her sons chose.
 *
 * The device-owner restriction DISALLOW_ADJUST_VOLUME would have been the tidy way to do this, and
 * it is not usable here: Android implements it by muting the master volume, which would leave her
 * with a silent phone, the exact thing this exists to prevent.
 *
 * Deliberate changes go through [pin] and [pinRingerMode], which move the remembered value instead
 * of fighting it. Those are the caregivers' SMS commands -- including putting her on vibration for
 * an hour in church -- and the fall alarm, which borrows the alarm stream at full volume and hands
 * it back afterwards.
 */
object VolumeGuard {

    private const val TAG = "VolumeGuard"

    /**
     * Everything she can reach with the keys and would miss if it were down: the ringer, its
     * notification twin, the alarm the fall countdown shouts through, and the radio.
     */
    private val GUARDED = intArrayOf(
        AudioManager.STREAM_RING,
        AudioManager.STREAM_NOTIFICATION,
        AudioManager.STREAM_ALARM,
        AudioManager.STREAM_MUSIC,
    )

    /**
     * The two streams Android ties to the ringer mode.
     *
     * Vibration is not a separate setting down here: it is ring volume zero. So while the phone is
     * deliberately on vibration or silent, putting the ring volume back where her sons left it
     * would drag the phone out of vibration, which would drag the volume back to zero, for as long
     * as anybody watched. The pinned level is kept and handed back when the ringing resumes.
     */
    private val RINGER_COUPLED = setOf(AudioManager.STREAM_RING, AudioManager.STREAM_NOTIFICATION)

    private const val PREFS = "volume_guard"

    private val main = Handler(Looper.getMainLooper())
    private val pinned = HashMap<Int, Int>()
    private var pinnedRingerMode: Int? = null
    private var observer: ContentObserver? = null
    private var store: android.content.SharedPreferences? = null

    /** True while we are the ones moving the volume, so our own writes are not fought. */
    @Volatile
    private var applying = false

    fun start(context: Context) {
        if (observer != null) return
        val app = context.applicationContext
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return

        // What her sons last chose outlives a reboot. Reading the levels off the phone would be
        // wrong exactly when it matters: a phone that restarts in church reads a ringer of zero,
        // and would hold her at zero for good once the vibration was lifted.
        val saved = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        store = saved
        val currentMode = runCatching { am.ringerMode }.getOrNull()
        pinnedRingerMode = if (saved.contains(KEY_MODE)) saved.getInt(KEY_MODE, AudioManager.RINGER_MODE_NORMAL)
        else currentMode
        val quiet = isQuiet()
        for (stream in GUARDED) {
            val key = keyFor(stream)
            when {
                saved.contains(key) -> pinned[stream] = saved.getInt(key, 0)
                // Nothing remembered yet: take what the phone is on, unless it is on vibration,
                // where the ringer reads zero and means nothing.
                quiet && stream in RINGER_COUPLED -> Unit
                else -> runCatching { pinned[stream] = am.getStreamVolume(stream) }
            }
        }
        remember()

        val watcher = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) = restore(app)
            override fun onChange(selfChange: Boolean, uri: android.net.Uri?) = restore(app)
        }
        observer = watcher
        runCatching {
            app.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, watcher)
        }.onFailure { Log.w(TAG, "could not watch the volume settings", it) }

        // The ringer mode has its own broadcast and does not always surface as a settings change.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                restore(app)
            }
        }
        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION),
            ContextCompat.RECEIVER_EXPORTED,
        )

        Log.i(TAG, "guarding the volume at ${pinned.entries.joinToString { "${it.key}=${it.value}" }}")
    }

    /** Set a stream and remember the new value as the one to hold. */
    fun pin(context: Context, stream: Int, volume: Int) {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val wanted = volume.coerceIn(0, runCatching { am.getStreamMaxVolume(stream) }.getOrDefault(volume))
        pinned[stream] = wanted
        remember()
        if (isQuiet() && stream in RINGER_COUPLED) return
        applying = true
        runCatching { am.setStreamVolume(stream, wanted, 0) }
            .onFailure { Log.w(TAG, "could not set stream $stream", it) }
        applying = false
    }

    /**
     * Put her on silent or vibration, or take her off it. The caregivers' command for church, and
     * the only reason the ringer is ever allowed to go quiet.
     */
    fun pinRingerMode(context: Context, mode: Int) {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        pinnedRingerMode = mode
        remember()
        applying = true
        runCatching { am.ringerMode = mode }
        if (mode == AudioManager.RINGER_MODE_NORMAL) {
            // Coming off vibration: the ringer is back at whatever zero the mode left it on, so
            // hand it the level her sons chose, or she would ring at nothing.
            for (stream in RINGER_COUPLED) {
                pinned[stream]?.let { wanted -> runCatching { am.setStreamVolume(stream, wanted, 0) } }
            }
        }
        applying = false
    }

    private const val KEY_MODE = "ringer_mode"

    private fun keyFor(stream: Int) = "stream_$stream"

    private fun remember() {
        val saved = store ?: return
        saved.edit().apply {
            for ((stream, volume) in pinned) putInt(keyFor(stream), volume)
            pinnedRingerMode?.let { putInt(KEY_MODE, it) }
        }.apply()
    }

    private fun isQuiet(): Boolean =
        pinnedRingerMode != null && pinnedRingerMode != AudioManager.RINGER_MODE_NORMAL

    /** What a stream is meant to be, for whoever needs to hand it back afterwards. */
    fun pinnedVolume(stream: Int): Int? = pinned[stream]

    private fun restore(context: Context) {
        if (applying || observer == null) return
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return

        applying = true
        try {
            // The mode first: it decides what the ring volume is allowed to be.
            pinnedRingerMode?.let { wanted ->
                val current = runCatching { am.ringerMode }.getOrNull()
                if (current != null && current != wanted) {
                    Log.i(TAG, "ringer mode moved to $current; putting it back to $wanted")
                    runCatching { am.ringerMode = wanted }
                }
            }
            val quiet = isQuiet()
            for ((stream, wanted) in pinned) {
                if (quiet && stream in RINGER_COUPLED) continue
                val current = runCatching { am.getStreamVolume(stream) }.getOrNull() ?: continue
                if (current == wanted) continue
                Log.i(TAG, "volume on stream $stream moved to $current; putting it back to $wanted")
                runCatching { am.setStreamVolume(stream, wanted, 0) }
            }
        } finally {
            applying = false
        }
    }
}
