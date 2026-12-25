package com.seniorenlauncher.service

import android.content.Context
import com.seniorenlauncher.R
import com.seniorenlauncher.util.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Say who is calling, out loud, while it rings. The same for a phone call and a WhatsApp call.
 *
 * She sees badly and hears badly, so the name is both spoken and shown; this is the spoken
 * half. The ringtone would otherwise drown it: on this handset the accessibility stream is
 * aliased to music, so audio focus does not duck STREAM_RING at all and the ring volume has
 * to be taken down for the sentence and put back afterwards. It repeats a few times because a
 * single announcement is easy to miss, and stops the moment the call stops ringing.
 */
object CallAnnouncer {
    fun announce(context: Context, callerName: String?, isRinging: () -> Boolean) {
        val text = callerName
            ?.let { context.getString(R.string.incall_announce, it) }
            ?: context.getString(R.string.incall_announce_unknown)

        CoroutineScope(Dispatchers.Main).launch {
            try {
                repeat(4) { round ->
                    if (!isRinging()) return@launch
                    VolumeGuard.lowerRinger(context, true)
                    Speaker.say(text)
                    delay(2800)
                    VolumeGuard.lowerRinger(context, false)
                    if (round < 3) delay(3500)
                }
            } finally {
                // Whatever happens -- answered, rejected, cancelled -- she must not be left with a
                // phone that rings at volume 1 for the rest of the day.
                VolumeGuard.lowerRinger(context, false)
                Speaker.stop()
            }
        }
    }
}
