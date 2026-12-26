package com.seniorenlauncher.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.seniorenlauncher.util.ContactNames
import com.seniorenlauncher.util.PhoneNumbers
import com.seniorenlauncher.util.WhatsAppActions

/**
 * Presses "Videollamada" in the question WhatsApp asks when another app starts a call.
 *
 * WhatsApp always asks it and offers no way to start the call without it, so a video call took a
 * second, small button that is hard to find with poor sight.
 *
 * This subscribes to no accessibility events at all. It looks at the screen only after the video
 * button in this launcher was pressed, for a few seconds, and only answers a question about a video
 * call to that same person. Anything else in front of it, it leaves to her and stops looking.
 * When the service is switched off the question simply stays on screen.
 */
class VideoCallConfirmer : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var expected: Expected? = null

    private class Expected(val name: String, val number: String, val deadline: Long)

    private val look = object : Runnable {
        override fun run() {
            val call = expected ?: return
            if (SystemClock.elapsedRealtime() >= call.deadline) {
                Log.i(TAG, "no question appeared")
                expected = null
                return
            }
            if (answer(call)) expected = null else handler.postDelayed(this, INTERVAL_MS)
        }
    }

    override fun onServiceConnected() {
        // The node cache is kept fresh by events, and none are delivered here.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setCacheEnabled(false)
        instance = this
    }

    override fun onDestroy() {
        disarm()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = disarm()

    private fun disarm() {
        handler.removeCallbacks(look)
        expected = null
    }

    private fun arm(name: String, number: String) {
        disarm()
        expected = Expected(name, number, SystemClock.elapsedRealtime() + WINDOW_MS)
        handler.postDelayed(look, INTERVAL_MS)
    }

    /** True once there is nothing more to look for: answered, or somebody else's question. */
    private fun answer(call: Expected): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != WhatsAppActions.PACKAGE) return false
        val confirm = root.byId("android:id/button1") ?: return false
        if (root.byId("android:id/button2") == null) return false
        val title = root.byId("${WhatsAppActions.PACKAGE}:id/alertTitle")?.text ?: return false
        if (!isVideoQuestion(title.toString(), confirm.text?.toString().orEmpty(), call.name) {
                PhoneNumbers.same(it, call.number, this)
            }
        ) {
            Log.i(TAG, "another question is on screen, leaving it alone")
            return true
        }
        if (!confirm.isEnabled || SystemClock.elapsedRealtime() >= call.deadline) return false
        val pressed = confirm.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (pressed) Log.i(TAG, "video call confirmed")
        return pressed
    }

    private fun AccessibilityNodeInfo.byId(id: String): AccessibilityNodeInfo? =
        findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser }

    companion object {
        private const val TAG = "VideoCallConfirmer"
        private const val INTERVAL_MS = 150L
        private const val WINDOW_MS = 8_000L

        /** WhatsApp's own words, whole. Any other wording is left for her to answer. */
        private val CALL_QUESTION = Regex("¿?(?:deseas|quieres) llamar a (.+?) ?\\?", RegexOption.IGNORE_CASE)
        private const val VIDEO_BUTTON = "Videollamada"

        /** Marks that only steer text direction, which WhatsApp puts around numbers. */
        private val INVISIBLE = Regex("\\p{Cf}")
        private val SPACES = Regex("[\\s\\u00A0\\u202F]+")

        @Volatile
        private var instance: VideoCallConfirmer? = null

        /** Call right after her own press on the video button has opened WhatsApp for this person. */
        fun expectQuestion(name: String, number: String) {
            instance?.arm(name, number) ?: Log.i(TAG, "service is off, WhatsApp will ask")
        }

        /**
         * Whether this is WhatsApp's question "call [name]?" with a video call as its answer. It
         * names the person by number, or by the name in the address book.
         */
        internal fun isVideoQuestion(
            title: String,
            button: String,
            name: String,
            isTheirNumber: (String) -> Boolean,
        ): Boolean {
            if (!plain(button).equals(VIDEO_BUTTON, ignoreCase = true)) return false
            val who = CALL_QUESTION.matchEntire(plain(title))?.groupValues?.get(1) ?: return false
            if (who.none(Char::isLetter)) return isTheirNumber(who)
            return ContactNames.folded(who) == ContactNames.folded(name)
        }

        private fun plain(text: String) = text.replace(INVISIBLE, "").replace(SPACES, " ").trim()
    }
}
