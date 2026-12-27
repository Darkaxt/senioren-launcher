package com.seniorenlauncher.remote

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import com.seniorenlauncher.service.FallAlarm
import com.seniorenlauncher.service.SOSService
import com.seniorenlauncher.service.SeniorInCallService
import com.seniorenlauncher.service.WhatsAppCallListener

/**
 * Whether this is a bad moment to replace the launcher: a call that rings or goes on, an SOS or a
 * fall alarm. Replacing it would end what it is doing. Only the app that installs updates asks, and
 * the permission is only for apps signed with our key. That it answers also shows it that we run.
 */
class BusyProvider : ContentProvider() {

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        // The framework leaves checking a call() to the provider.
        requireContext().enforceCallingPermission("com.seniorenlauncher.permission.UPDATES", "busy")
        return Bundle().apply {
            putBoolean(
                "busy",
                // The fall alarm before the SOS service: it lets go only when the service has it.
                SeniorInCallService.isBusy || WhatsAppCallListener.hasCall ||
                    FallAlarm.isBusy || SOSService.isActive,
            )
        }
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0
}
