package com.seniorenlauncher.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether the emporia flip cover is shut.
 *
 * The cover is a hall switch. It reaches us two ways, and we take whichever arrives:
 *
 *  - emporia's own broadcasts, [ACTION_COVER] and [ACTION_HALL], carrying a hall-state extra.
 *    These are the useful ones, because they arrive whatever has focus -- and with the cover shut
 *    emporia's own cover activity is in front, not us.
 *  - the raw keys, KEY_F5 (closed) and KEY_F6 (opened). There is no st_keys.kl keylayout on this
 *    device, so Android falls back to Generic.kl and the switch surfaces as ordinary F5/F6
 *    keycodes. MainActivity forwards them. This only works while we hold focus, so it is the
 *    fallback, not the mechanism.
 *
 * If the broadcasts turn out to be signature-protected and never reach us, the fallback is all we
 * have and the cover overlay can only appear when the launcher was already in front.
 */
object CoverState {

    private const val TAG = "CoverState"

    const val ACTION_COVER = "com.emporia.broadcast.ACTION_COVER"
    const val ACTION_HALL = "com.emporia.hall_changed"

    private val _closed = MutableStateFlow(false)
    val closed: StateFlow<Boolean> = _closed

    /** True once either broadcast has ever been seen, so we know whether they reach us at all. */
    @Volatile
    var broadcastsObserved = false
        private set

    private const val PREFS = "cover_state"
    private const val KEY_CLOSED = "closed"

    private var prefs: android.content.SharedPreferences? = null

    fun setClosed(closed: Boolean, source: String) {
        if (_closed.value == closed) return
        Log.i(TAG, "cover ${if (closed) "CLOSED" else "OPENED"} (via $source)")
        _closed.value = closed
        prefs?.edit()?.putBoolean(KEY_CLOSED, closed)?.apply()
    }

    /**
     * What the cover was doing when we last knew.
     *
     * Nothing on this device lets an app ask the hall switch its current state: it is the input
     * device `st_keys`, which an app cannot open, there is no hall sensor in the sensor list and no
     * settings key carries it, and emporia's broadcast is edge-triggered. So after a reboot we knew
     * nothing until the cover was next moved -- and since the phone usually reboots sitting shut,
     * that meant emporia's unreadable clock, which is exactly how the owner found it.
     *
     * Remembering the last state gets both ordinary cases right, because the cover is rarely moved
     * while the phone is off. If it is moved, the error is corrected the next time the cover
     * actually moves, and a wrong "closed" is corrected sooner than that: a finger cannot reach the
     * launcher through a shut cover, so her touching it says the cover is open.
     */
    fun restore(context: Context) {
        val store = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = store
        val remembered = store.getBoolean(KEY_CLOSED, false)
        if (remembered != _closed.value) {
            Log.i(TAG, "cover ${if (remembered) "CLOSED" else "OPENED"} (via remembered state)")
            _closed.value = remembered
        }
    }

    /**
     * Someone touched the launcher, so the cover is open.
     *
     * A finger cannot reach the launcher through a shut cover. The cover window and the two domes
     * sit above it and take every touch that can physically land, and the rest of the panel is
     * under the moulded plastic. So unlike being resumed -- which an alarm, a message, the SOS
     * screen or an `am start` over adb can all cause with the cover still shut, and which cost the
     * owner his cover screen once -- a touch is the cover's own word in all but name.
     *
     * A touch and not a keypress. The hall switch reaches this activity as an F5 key as well as a
     * broadcast, so anything that counts key events as interaction hears the cover shutting and
     * calls it a finger.
     *
     * It overrules even an observed "closed" on purpose. Since the launcher paints a black veil
     * while the cover is shut, the cost of believing a stale "closed" is a dark panel she cannot
     * get out of, and the only thing that could put her there is a cover opening whose broadcast
     * never reached us. Her touch has to be enough to undo that.
     */
    fun correctOpenOnTouch(source: String) {
        if (!_closed.value) return
        setClosed(false, source)
    }

    fun register(context: Context) {
        val filter = IntentFilter().apply {
            addAction(ACTION_COVER)
            addAction(ACTION_HALL)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                broadcastsObserved = true
                ctx?.let { TorchMemory.onLidMoved(it) }
                val closed = readHallState(intent)
                if (closed == null) {
                    // Log the whole payload once rather than guessing: the extra's name and sense
                    // are emporia's, and this is how we learn them on the handset.
                    Log.w(TAG, "$action with no readable hall state; extras=${intent.extras?.keySet()?.joinToString()}")
                    return
                }
                setClosed(closed, action)
            }
        }
        // Exported, because the sender is emporia's app, not us. Nothing here acts on the
        // broadcast beyond setting a boolean, so a spoofed one can at worst show the cover
        // overlay while the cover is open, which the F5/F6 fallback corrects.
        ContextCompat.registerReceiver(
            context.applicationContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED
        )
    }

    /**
     * emporia's extra is undocumented. Accept the name we have seen ("hallstate") and the obvious
     * variants, as boolean or int, rather than pinning one shape we have not verified.
     */
    private fun readHallState(intent: Intent): Boolean? {
        for (key in arrayOf("hallstate", "hall_state", "state", "cover_state", "coverstate")) {
            if (!intent.hasExtra(key)) continue
            intent.extras?.get(key)?.let { value ->
                return when (value) {
                    is Boolean -> value
                    is Int -> value != 0
                    is String -> value.equals("true", true) || value == "1"
                    else -> null
                }
            }
        }
        return null
    }
}
