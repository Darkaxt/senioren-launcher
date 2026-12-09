package com.seniorenlauncher.util

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.util.Log

/**
 * WhatsApp actions for one contact.
 *
 * A registered WhatsApp writes one row per action into the system contacts database for every
 * number it recognises — the same rows the stock Contacts app turns into its "WhatsApp video call"
 * entry. Launching one is an ACTION_VIEW on that row, addressed to WhatsApp. There is no public
 * deep link for a WhatsApp call, so this is the only way to place one; `wa.me` can open a chat but
 * never a call.
 *
 * Everything here resolves to null when WhatsApp is not installed, not registered, or the number is
 * not in the system address book, so the caller can simply not offer the action.
 */
object WhatsAppActions {
    const val PACKAGE = "com.whatsapp"

    const val MIME_VIDEO_CALL = "vnd.android.cursor.item/vnd.com.whatsapp.video.call"
    const val MIME_VOICE_CALL = "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"
    const val MIME_CHAT = "vnd.android.cursor.item/vnd.com.whatsapp.profile"

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(PACKAGE, 0)
        true
    } catch (e: Exception) {
        false
    }

    /** Id of the WhatsApp [mimeType] row for whoever owns [phoneNumber], or null if there is none. */
    fun findActionRow(context: Context, phoneNumber: String, mimeType: String): Long? {
        if (phoneNumber.isBlank() || !isInstalled(context)) return null
        val contactId = findSystemContactId(context, phoneNumber) ?: return null
        return try {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data._ID),
                "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                arrayOf(contactId.toString(), mimeType),
                null
            )?.use { if (it.moveToFirst()) it.getLong(0) else null }
        } catch (e: Exception) {
            Log.w("WhatsAppActions", "data row lookup failed", e)
            null
        }
    }

    /** Starts the WhatsApp action for the given data row id. Returns false if it could not start. */
    fun startAction(context: Context, rowId: Long): Boolean = try {
        val intent = Intent(
            Intent.ACTION_VIEW,
            ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, rowId)
        ).setPackage(PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (e: Exception) {
        Log.w("WhatsAppActions", "could not start WhatsApp action", e)
        false
    }

    private fun findSystemContactId(context: Context, phoneNumber: String): Long? = try {
        val lookup = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phoneNumber)
        )
        context.contentResolver.query(
            lookup,
            arrayOf(ContactsContract.PhoneLookup.CONTACT_ID),
            null,
            null,
            null
        )?.use { if (it.moveToFirst()) it.getLong(0) else null }
    } catch (e: Exception) {
        // Missing READ_CONTACTS, or a provider that refuses the lookup.
        Log.w("WhatsAppActions", "phone lookup failed", e)
        null
    }
}
