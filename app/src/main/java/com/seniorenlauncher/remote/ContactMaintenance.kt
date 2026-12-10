package com.seniorenlauncher.remote

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.QuickContact
import com.seniorenlauncher.remote.MaintenanceParsing.Command
import com.seniorenlauncher.remote.MaintenanceParsing.Match
import com.seniorenlauncher.ui.screens.fetchAllDeviceContacts
import com.seniorenlauncher.util.AlarmScheduler
import java.io.File
import java.security.MessageDigest

/**
 * The caregivers' maintenance of her phone: who is in her list, who is called when she falls, who
 * may give the phone commands, their photos, blocked numbers and alarms.
 *
 * Reached by SMS and by the relay alike, through the same dispatcher, so there is one vocabulary.
 * Two refusals protect the family from themselves: the phone never ends up with nobody allowed to
 * command it by SMS, and never with nobody to call when she falls.
 */
object ContactMaintenance {

    private const val TAG = "ContactMaintenance"
    private const val PHOTO_DIR = "contact_photos"

    fun handles(text: String): Boolean = MaintenanceParsing.handles(text)

    suspend fun run(context: Context, text: String): String {
        val command = MaintenanceParsing.parse(text) ?: return context.getString(R.string.sms_reply_unknown_command)
        return runCatching { carry(context, command) }
            .onFailure { Log.w(TAG, "maintenance failed: ${it.javaClass.simpleName}") }
            .getOrElse { context.getString(R.string.sms_reply_maint_failed) }
    }

    private suspend fun carry(context: Context, command: Command): String {
        val db = LauncherApp.instance.database
        val dao = db.contactDao()
        val all = dao.getAllSync()
        fun named(id: Long) = all.firstOrNull { it.id == id }
        return when (command) {
            is Command.Usage -> context.getString(R.string.sms_reply_maint_usage, command.usage)

            is Command.Save -> {
                HiddenNumbers.show(context, command.number)
                val existing = all.firstOrNull { MaintenanceParsing.sameNumber(it.phoneNumber, command.number) }
                if (existing != null) {
                    dao.insert(existing.copy(name = command.name))
                } else {
                    dao.insert(QuickContact(name = command.name, phoneNumber = command.number, sortOrder = nextOrder(all)))
                }
                context.getString(R.string.sms_reply_contact_saved, command.name)
            }

            is Command.Edit -> {
                val contact = named(command.id) ?: return context.getString(R.string.sms_reply_contact_not_found)
                dao.insert(contact.copy(name = command.name, phoneNumber = command.number))
                context.getString(R.string.sms_reply_contact_saved, command.name)
            }

            is Command.Remove -> {
                val saved = all.map { MaintenanceParsing.Person(it.id, it.name, it.phoneNumber) }
                val book = fetchAllDeviceContacts(context).map { MaintenanceParsing.Person(-1, it.name, it.number) }
                when (val match = MaintenanceParsing.resolve(command.target, saved, book)) {
                    is Match.Saved -> {
                        val contact = named(match.id)!!
                        val others = all.filter { it.id != contact.id }
                        if (contact.canCommand && all.any { it.canCommand } && others.none { it.canCommand }) {
                            return context.getString(R.string.sms_reply_last_commander)
                        }
                        if (contact.isSosContact && others.none { it.isSosContact }) {
                            return context.getString(R.string.sms_reply_last_sos)
                        }
                        dao.delete(contact)
                        deletePhotoFiles(context, contact.id)
                        // So the same number does not come back from the address book.
                        HiddenNumbers.hide(context, contact.phoneNumber)
                        context.getString(R.string.sms_reply_contact_deleted, contact.name)
                    }
                    is Match.Book -> {
                        HiddenNumbers.hide(context, match.number)
                        context.getString(R.string.sms_reply_contact_deleted, match.name)
                    }
                    is Match.Ambiguous ->
                        context.getString(R.string.sms_reply_contact_ambiguous, match.names.joinToString(", "))
                    Match.None -> context.getString(R.string.sms_reply_contact_not_found)
                }
            }

            is Command.Sos -> {
                val contact = named(command.id) ?: return context.getString(R.string.sms_reply_contact_not_found)
                if (!command.on && contact.isSosContact && all.none { it.id != contact.id && it.isSosContact }) {
                    return context.getString(R.string.sms_reply_last_sos)
                }
                dao.insert(contact.copy(isSosContact = command.on))
                context.getString(if (command.on) R.string.sms_reply_sos_on else R.string.sms_reply_sos_off, contact.name)
            }

            is Command.MayCommand -> {
                val contact = named(command.id) ?: return context.getString(R.string.sms_reply_contact_not_found)
                if (!command.on && contact.canCommand && all.none { it.id != contact.id && it.canCommand }) {
                    return context.getString(R.string.sms_reply_last_commander)
                }
                dao.insert(contact.copy(canCommand = command.on))
                context.getString(
                    if (command.on) R.string.sms_reply_command_on else R.string.sms_reply_command_off, contact.name,
                )
            }

            is Command.Order -> {
                val order = MaintenanceParsing.reorder(all.map { it.id }, command.ids)
                order.forEachIndexed { index, id -> named(id)?.let { dao.insert(it.copy(sortOrder = index)) } }
                context.getString(R.string.sms_reply_order_saved)
            }

            is Command.RemovePhoto -> {
                val contact = named(command.id) ?: return context.getString(R.string.sms_reply_contact_not_found)
                dao.insert(contact.copy(photoUri = null))
                deletePhotoFiles(context, contact.id)
                context.getString(R.string.sms_reply_photo_removed, contact.name)
            }

            is Command.Unblock -> {
                val blocked = db.blockedDao().getAllSync().filter { MaintenanceParsing.sameNumber(it.phoneNumber, command.number) }
                if (blocked.isEmpty()) return context.getString(R.string.sms_reply_not_found)
                blocked.forEach { db.blockedDao().delete(it) }
                context.getString(R.string.sms_reply_unblock_ok, command.number)
            }

            is Command.RemoveAlarm -> {
                val alarm = db.alarmDao().getAllSync().firstOrNull { it.id == command.id }
                    ?: return context.getString(R.string.sms_reply_not_found)
                AlarmScheduler.cancelAlarm(context, alarm)
                db.alarmDao().delete(alarm)
                context.getString(R.string.sms_reply_alarm_removed)
            }
        }
    }

    private fun nextOrder(all: List<QuickContact>) = (all.maxOfOrNull { it.sortOrder } ?: -1) + 1

    /**
     * A photo a caregiver sent over the relay, for the saved contact [contactId].
     *
     * Kept in the launcher's private files under a name that carries its fingerprint, so a new
     * photo is a new file (no image cache can show the old one) and the caregivers' app can tell
     * from the state which photo the phone has.
     */
    suspend fun setPhoto(context: Context, contactId: Long, base64: String): String {
        val dao = LauncherApp.instance.database.contactDao()
        val contact = dao.getAllSync().firstOrNull { it.id == contactId }
            ?: return context.getString(R.string.sms_reply_contact_not_found)
        val bytes = runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrNull()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bytes == null || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return context.getString(R.string.sms_reply_photo_bad)
        }
        deletePhotoFiles(context, contactId)
        val dir = File(context.filesDir, PHOTO_DIR).apply { mkdirs() }
        val file = File(dir, "$contactId-${fingerprint(bytes)}.jpg")
        file.writeBytes(bytes)
        dao.insert(contact.copy(photoUri = Uri.fromFile(file).toString()))
        return context.getString(R.string.sms_reply_photo_set, contact.name)
    }

    private fun deletePhotoFiles(context: Context, contactId: Long) {
        File(context.filesDir, PHOTO_DIR).listFiles { file -> file.name.startsWith("$contactId-") }
            ?.forEach { it.delete() }
    }

    /** Eight hex digits of the photo's SHA-1: enough to tell two photos of one person apart. */
    fun fingerprint(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).take(4).joinToString("") { "%02x".format(it) }

    /**
     * The fingerprint the state reports for a contact's photo: the one in the file name for a
     * photo a caregiver sent, otherwise one taken from the address of a photo chosen on the phone.
     */
    fun photoFingerprint(photoUri: String?): String? {
        if (photoUri.isNullOrBlank()) return null
        Regex("/$PHOTO_DIR/\\d+-([0-9a-f]{8})\\.jpg$").find(photoUri)?.let { return it.groupValues[1] }
        return fingerprint(photoUri.toByteArray())
    }
}

/**
 * Address-book numbers the caregivers removed from her lists. The address book itself is left
 * alone: the launcher may read it, not write it, and hiding is enough for her not to see them.
 */
object HiddenNumbers {
    private const val PREFS = "contact_maintenance"
    private const val KEY = "hidden"

    private fun keys(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty()

    fun isHidden(context: Context, number: String): Boolean =
        MaintenanceParsing.numberKey(number).let { it.isNotEmpty() && it in keys(context) }

    fun hide(context: Context, number: String) = update(context) { it + MaintenanceParsing.numberKey(number) }

    fun show(context: Context, number: String) = update(context) { it - MaintenanceParsing.numberKey(number) }

    private fun update(context: Context, change: (Set<String>) -> Set<String>) {
        val next = change(keys(context)).filter { it.isNotEmpty() }.toSet()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(KEY, next).apply()
    }
}
