package com.seniorenlauncher.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.seniorenlauncher.util.WhatsAppActions

/**
 * Notices a WhatsApp call coming in, so its caller is announced like any other.
 *
 * WhatsApp does not tell the phone app about its calls; its notification is the only sign of one.
 * Android's access is to every notification, so this looks at nothing but WhatsApp's incoming-call
 * one, takes the caller's name from it, and keeps and sends nothing. Messages are never read.
 *
 * The same notification carries the answer and hang-up buttons, which is what lets the green and
 * red domes of the shut cover work for these calls.
 */
class WhatsAppCallListener : NotificationListenerService() {
    @Volatile
    private var ringing: String? = null
    @Volatile
    private var current: String? = null

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != WhatsAppActions.PACKAGE) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val notification = sbn.notification
        if (notification.category != Notification.CATEGORY_CALL) return
        val extras = notification.extras
        @Suppress("DEPRECATION")
        val caller = (extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)?.name
            ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString()?.takeIf { it.isNotBlank() }
        val answer = action(notification, Notification.EXTRA_ANSWER_INTENT, ANSWER)
        val hangUp = action(notification, Notification.EXTRA_DECLINE_INTENT, HANG_UP)
            ?: action(notification, Notification.EXTRA_HANG_UP_INTENT, HANG_UP)
        if (current != sbn.key || (answer == null) != (ringing == null)) {
            Log.i(TAG, "call: type ${extras.getInt(Notification.EXTRA_CALL_TYPE, 0)}, " +
                "buttons ${notification.actions?.map { it.title }}, answer ${answer != null}, hang up ${hangUp != null}")
        }
        current = sbn.key
        CoverOverlay.showCall(this, CoverOverlay.AppCall(caller, answer, hangUp))
        if (answer == null) {
            // The same notification turns into the ongoing call once it is answered.
            if (sbn.key == ringing) ringing = null
            return
        }
        // It is posted again and again while it rings.
        if (sbn.key == ringing) return
        ringing = sbn.key
        CallAnnouncer.announce(this, caller) { ringing == sbn.key }
    }

    /** The button's own intent: from the call style when WhatsApp uses it, else by its label. */
    private fun action(notification: Notification, extra: String, label: Regex): PendingIntent? {
        @Suppress("DEPRECATION")
        val styled = notification.extras.getParcelable<PendingIntent>(extra)
        return styled ?: notification.actions
            ?.firstOrNull { it.title != null && label.containsMatchIn(it.title) }?.actionIntent
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.key != current) return
        endCall()
    }

    private fun endCall() {
        ringing = null
        current = null
        CoverOverlay.clearCall(this)
    }

    override fun onListenerDisconnected() = endCall()

    private companion object {
        const val TAG = "WhatsAppCall"
        val ANSWER = Regex("contest|respond|acept|answer|accept|opnemen|beantwoord", RegexOption.IGNORE_CASE)
        val HANG_UP = Regex("rechaz|colgar|finaliz|declin|reject|hang|end|weiger|ophang", RegexOption.IGNORE_CASE)
    }
}
