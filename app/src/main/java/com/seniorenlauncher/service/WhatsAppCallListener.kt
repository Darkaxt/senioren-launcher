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
 * Android's access is to every notification, so this looks at nothing but WhatsApp's call one,
 * takes the caller's name from it, and keeps, logs and sends nothing. Messages are never read.
 *
 * The same notification carries the answer and hang-up buttons, which is what lets the green and
 * red domes of the shut cover work for these calls. Without usable buttons the domes stay with
 * emporia.
 */
class WhatsAppCallListener : NotificationListenerService() {
    @Volatile
    private var ringing: String? = null
    @Volatile
    private var current: String? = null
        set(value) {
            field = value
            hasCall = value != null
        }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != WhatsAppActions.PACKAGE) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val notification = sbn.notification
        if (notification.category != Notification.CATEGORY_CALL) {
            // The call's own notification has turned into something else, a missed call for one.
            if (sbn.key == current) endCall()
            return
        }
        val extras = notification.extras
        val type = extras.getInt(Notification.EXTRA_CALL_TYPE, 0)
        val answer = action(notification, Notification.EXTRA_ANSWER_INTENT, ANSWER)
        val hangUp = action(notification, Notification.EXTRA_DECLINE_INTENT, HANG_UP)
            ?: action(notification, Notification.EXTRA_HANG_UP_INTENT, HANG_UP)
        val incoming = answer != null || type == Notification.CallStyle.CALL_TYPE_INCOMING
        if (!incoming && hangUp == null) {
            // Nothing to press and nobody ringing: not a call she can do anything about.
            if (sbn.key == current) endCall()
            return
        }

        if (sbn.key != current) {
            // Another notification has taken the call over, or it is another call.
            ringing = null
            current = sbn.key
            Log.i(TAG, "call: type $type, answer ${answer != null}, hang up ${hangUp != null}")
        }
        @Suppress("DEPRECATION")
        val caller = (extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)?.name
            ?: extras.getCharSequence(Notification.EXTRA_TITLE))?.toString()?.takeIf { it.isNotBlank() }

        val usable = hangUp != null && (!incoming || answer != null)
        if (usable) CoverOverlay.showCall(this, CoverOverlay.AppCall(caller, answer, hangUp))
        else CoverOverlay.clearCall(this)

        if (!incoming) {
            // The same notification turns into the ongoing call once it is answered.
            ringing = null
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
            ?.firstOrNull {
                // A button that asks for text is a reply, whatever it is called.
                it.title != null && it.remoteInputs.isNullOrEmpty() && label.matches(it.title.trim())
            }?.actionIntent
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

    internal companion object {
        private const val TAG = "WhatsAppCall"

        /** A WhatsApp call is ringing or going on. */
        @Volatile
        var hasCall = false
            private set

        private const val CALL = "(?: (?:la |de )?(?:llamada|videollamada|call|video call|oproep|gesprek))?"

        /** Whole labels: "Responder con mensaje" answers nobody, and "Send" is not "End". */
        val ANSWER = Regex(
            "(?:contestar|responder|aceptar|answer|accept|opnemen|beantwoorden)$CALL", RegexOption.IGNORE_CASE
        )
        val HANG_UP = Regex(
            "(?:rechazar|colgar|finalizar|terminar|decline|reject|hang up|end|weigeren|ophangen)$CALL",
            RegexOption.IGNORE_CASE
        )
    }
}
