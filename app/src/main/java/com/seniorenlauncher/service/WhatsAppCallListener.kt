package com.seniorenlauncher.service

import android.app.Notification
import android.app.Person
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.seniorenlauncher.util.WhatsAppActions

/**
 * Notices a WhatsApp call coming in, so its caller is announced like any other.
 *
 * WhatsApp does not tell the phone app about its calls; its notification is the only sign of one.
 * Android's access is to every notification, so this looks at nothing but WhatsApp's incoming-call
 * one, takes the caller's name from it, and keeps and sends nothing. Messages are never read.
 */
class WhatsAppCallListener : NotificationListenerService() {
    @Volatile
    private var ringing: String? = null

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != WhatsAppActions.PACKAGE) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val extras = sbn.notification.extras
        if (extras.getInt(Notification.EXTRA_CALL_TYPE, 0) != Notification.CallStyle.CALL_TYPE_INCOMING) {
            // The same notification turns into the ongoing call once it is answered.
            if (sbn.key == ringing) ringing = null
            return
        }
        // It is posted again and again while it rings.
        if (sbn.key == ringing) return
        ringing = sbn.key
        @Suppress("DEPRECATION")
        val caller = extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)?.name
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)
        CallAnnouncer.announce(this, caller?.toString()?.takeIf { it.isNotBlank() }) { ringing == sbn.key }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.key == ringing) ringing = null
    }

    override fun onListenerDisconnected() {
        ringing = null
    }
}
