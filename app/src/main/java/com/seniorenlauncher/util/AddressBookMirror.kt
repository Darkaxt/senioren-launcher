package com.seniorenlauncher.util

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.RawContacts
import android.util.Log
import com.seniorenlauncher.data.model.QuickContact

/**
 * Copies her saved contacts into the phone's own address book, one way.
 *
 * WhatsApp only recognises, and only offers calls to, people in the system address book (see
 * [WhatsAppActions]). The launcher's list stays the one that counts. Only entries carrying our own
 * source id in the phone's local account are ever touched, so whatever else is in the address book,
 * a synchronised copy of ours included, is left alone.
 */
object AddressBookMirror {
    private const val PREFIX = "senioren-launcher:"

    /** Changes with the name or the number, so an edited contact is replaced and others are kept. */
    private fun sourceId(contact: QuickContact) =
        "$PREFIX${contact.id}:${contact.name}:${contact.phoneNumber}"

    /** Our rows are written without an account; some makers store that as a named local one. */
    private fun isLocal(context: Context, type: String?, name: String?): Boolean {
        if (type == null && name == null) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            type == RawContacts.getLocalAccountType(context) && name == RawContacts.getLocalAccountName(context)
    }

    fun sync(context: Context, contacts: List<QuickContact>) {
        try {
            val wanted = contacts.filter { it.phoneNumber.isNotBlank() }.associateBy { sourceId(it) }
            val present = mutableSetOf<String>()
            val operations = ArrayList<ContentProviderOperation>()
            context.contentResolver.query(
                RawContacts.CONTENT_URI,
                arrayOf(
                    RawContacts._ID, RawContacts.SOURCE_ID, RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME
                ),
                "${RawContacts.SOURCE_ID} LIKE ? AND ${RawContacts.DELETED} = 0",
                arrayOf("$PREFIX%"),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val source = cursor.getString(1)
                    // LIKE ignores case and reads "_" as any letter; the marker is exact.
                    if (!source.startsWith(PREFIX)) continue
                    if (!isLocal(context, cursor.getString(2), cursor.getString(3))) continue
                    if (source !in wanted || !present.add(source)) {
                        operations += ContentProviderOperation.newDelete(
                            ContentUris.withAppendedId(RawContacts.CONTENT_URI, cursor.getLong(0))
                        ).build()
                    }
                }
            } ?: return

            for ((source, contact) in wanted) {
                if (source in present) continue
                val raw = operations.size
                operations += ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                    .withValue(RawContacts.ACCOUNT_TYPE, null)
                    .withValue(RawContacts.ACCOUNT_NAME, null)
                    .withValue(RawContacts.SOURCE_ID, source)
                    .build()
                operations += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, raw)
                    .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(StructuredName.DISPLAY_NAME, contact.name)
                    .build()
                operations += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, raw)
                    .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                    .withValue(Phone.NUMBER, contact.phoneNumber)
                    .withValue(Phone.TYPE, Phone.TYPE_MOBILE)
                    .build()
            }
            if (operations.isNotEmpty()) {
                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
                Log.i("AddressBookMirror", "address book updated")
            }
        } catch (e: Exception) {
            // No WRITE_CONTACTS yet, or a provider that refuses: plain calls work without it, and
            // the next start or edit tries again. The class only, since a message can hold a number.
            Log.w("AddressBookMirror", "not updated: ${e.javaClass.simpleName}")
        }
    }
}
