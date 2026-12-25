package com.seniorenlauncher.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.seniorenlauncher.util.WhatsAppActions

/**
 * Presses "Videollamada" in the question WhatsApp asks when another app starts a call.
 *
 * WhatsApp always asks it and offers no way to start the call without it, so a video call took a
 * second, small button that is hard to find with poor sight.
 *
 * This subscribes to no accessibility events at all. It looks at the screen only after the video
 * button in this launcher was pressed, for a few seconds, and only acts on that one question.
 * When the service is switched off the question simply stays on screen.
 */
class VideoCallConfirmer : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var deadline = 0L

    private val look = object : Runnable {
        override fun run() {
            if (pressConfirm()) {
                Log.i(TAG, "video call confirmed")
            } else if (SystemClock.elapsedRealtime() < deadline) {
                handler.postDelayed(this, INTERVAL_MS)
            } else {
                Log.i(TAG, "no question appeared")
            }
        }
    }

    override fun onServiceConnected() {
        // The node cache is kept fresh by events, and none are delivered here.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setCacheEnabled(false)
        instance = this
    }

    override fun onDestroy() {
        handler.removeCallbacks(look)
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    private fun start() {
        handler.removeCallbacks(look)
        deadline = SystemClock.elapsedRealtime() + WINDOW_MS
        handler.postDelayed(look, INTERVAL_MS)
    }

    private fun pressConfirm(): Boolean {
        val root = rootInActiveWindow ?: return false
        if (root.packageName?.toString() != WhatsAppActions.PACKAGE) return false
        // A question has a title and both buttons; a plain error message has only the first one.
        if (root.byId("${WhatsAppActions.PACKAGE}:id/alertTitle") == null) return false
        if (root.byId("android:id/button2") == null) return false
        val confirm = root.byId("android:id/button1") ?: return false
        return confirm.isEnabled && confirm.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun AccessibilityNodeInfo.byId(id: String): AccessibilityNodeInfo? =
        findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser }

    companion object {
        private const val TAG = "VideoCallConfirmer"
        private const val INTERVAL_MS = 150L
        private const val WINDOW_MS = 8_000L

        @Volatile
        private var instance: VideoCallConfirmer? = null

        /** Call right after her own press on the video button has opened WhatsApp. */
        fun expectQuestion() {
            instance?.start() ?: Log.i(TAG, "service is off, WhatsApp will ask")
        }
    }
}
