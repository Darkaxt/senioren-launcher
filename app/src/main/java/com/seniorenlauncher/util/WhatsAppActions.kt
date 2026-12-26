package com.seniorenlauncher.util

import android.content.ContentUris
import android.content.Context
import android.content.Intent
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

    /**
     * Id of the WhatsApp [mimeType] row for exactly [phoneNumber], or null if there is none.
     *
     * By the number in the row itself, not by contact: one person in the address book can have
     * several numbers, and the first of their rows may belong to another one.
     */
    fun findActionRow(context: Context, phoneNumber: String, mimeType: String): Long? {
        if (!isInstalled(context)) return null
        val wanted = PhoneNumbers.canonical(phoneNumber, context) ?: return null
        return try {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data._ID, ContactsContract.Data.DATA1, ContactsContract.Data.DATA3),
                "${ContactsContract.Data.MIMETYPE} = ?",
                arrayOf(mimeType),
                null
            )?.use { rows ->
                while (rows.moveToNext()) {
                    val number = rowNumber(rows.getString(1), rows.getString(2))
                    if (PhoneNumbers.canonical(number, context) == wanted) return rows.getLong(0)
                }
                null
            }
        } catch (e: Exception) {
            // Missing READ_CONTACTS, or a provider that refuses.
            Log.w("WhatsAppActions", "data row lookup failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** The row's number: its account id ("34600000001@s.whatsapp.net"), else its visible label. */
    internal fun rowNumber(account: String?, label: String?): String? {
        val id = account?.substringBefore('@').orEmpty()
        if (account?.endsWith("@s.whatsapp.net") == true && id.isNotEmpty() && id.all(Char::isDigit)) return "+$id"
        val start = label?.indexOfFirst { it == '+' || it.isDigit() } ?: -1
        return if (start >= 0) label?.substring(start) else null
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
}
