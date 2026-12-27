package com.seniorenlauncher.service

import android.content.Context
import android.util.Log
import com.seniorenlauncher.R
import com.seniorenlauncher.util.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Say who is calling, out loud, while it rings. The same for a phone call and a WhatsApp call.
 *
 * She sees badly and hears badly, so the name is both spoken and shown; this is the spoken
 * half. The ringtone would otherwise drown it: on this handset the accessibility stream is
 * aliased to music, so audio focus does not duck STREAM_RING at all and the ring volume has
 * to be taken down for the sentence and put back afterwards. The phone rings first, at full
 * volume, and is only low while the voice is really speaking. The name is repeated a few times
 * because a single announcement is easy to miss, and stops the moment the call stops ringing.
 *
 * One announcement at a time: a newer call replaces the older one, and only the current one may
 * stop the voice or give the ringer back. A fall countdown outranks it, and a phone that was put
 * on vibration on purpose says nothing.
 *
 * Main thread only.
 */
object CallAnnouncer {
    private const val TAG = "CallAnnouncer"
    private const val ROUNDS = 4

    /** Ringing heard before the first name. */
    private const val FIRST_RING_MS = 3_000L

    /** The longest the ringer stays low for a voice that never says it has finished. */
    private const val SENTENCE_MS = 5_000L
    private const val PAUSE_MS = 3_500L
    private const val CHECK_MS = 200L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    /** Whoever may lower the ringer and stop the voice right now. */
    private var owner: Any? = null

    fun announce(context: Context, callerName: String?, isRinging: () -> Boolean) {
        cancel(context)
        // Asked again all along: she can be put on vibration, or fall, while it rings.
        val goesOn = { isRinging() && !VolumeGuard.isQuiet && !FallAlarm.isRunning }
        if (!goesOn()) return
        val me = Any()
        owner = me
        job = scope.launch {
            try {
                for (round in 1..ROUNDS) {
                    if (!lasts(if (round == 1) FIRST_RING_MS else PAUSE_MS, goesOn)) break
                    // An engine still starting would say it later, over whatever is going on then.
                    if (!Speaker.isReady) continue
                    // Without a voice that works offline her callers' names would go to a speech server.
                    val text = callerName?.takeIf { Speaker.isPrivate }
                        ?.let { context.getString(R.string.incall_announce, it) }
                        ?: context.getString(R.string.incall_announce_unknown)
                    VolumeGuard.lowerRinger(context, true)
                    var spoken = false
                    Speaker.say(text) { spoken = true }
                    lasts(SENTENCE_MS) { goesOn() && !spoken }
                    VolumeGuard.lowerRinger(context, false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "the caller could not be announced: ${e.javaClass.simpleName}")
            } finally {
                // Whatever happens -- answered, rejected, given up -- she must not be left with a
                // low ringer or a phone that goes on naming a caller who is gone.
                if (owner === me) release(context)
            }
        }
    }

    /** Stop naming the caller at once: another call, or something that matters more. */
    fun cancel(context: Context) {
        if (owner == null) return
        val running = job
        release(context)
        running?.cancel()
    }

    private fun release(context: Context) {
        owner = null
        job = null
        VolumeGuard.lowerRinger(context, false)
        Speaker.stop()
    }

    /** False as soon as [goesOn] is, true once [millis] have passed. */
    private suspend fun lasts(millis: Long, goesOn: () -> Boolean): Boolean {
        var left = millis
        while (left > 0) {
            if (!goesOn()) return false
            delay(CHECK_MS)
            left -= CHECK_MS
        }
        return goesOn()
    }
}
