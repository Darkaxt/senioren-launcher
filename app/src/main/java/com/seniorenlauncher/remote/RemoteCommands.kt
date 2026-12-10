package com.seniorenlauncher.remote

import android.content.Context
import android.util.Log
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.receiver.SmsReceiver
import com.seniorenlauncher.util.ContactNames

/**
 * Runs a relay command by handing it to the code that already runs SMS commands.
 *
 * There is deliberately no second vocabulary and no second implementation. Every command in
 * COMMANDS.md works over both transports because it is literally the same method that carries it
 * out; the socket is a cheaper envelope, not a different phone. The alternative -- a parallel set of
 * remote commands -- would drift, and the one that drifted would be the SMS path, which is the path
 * that has to work when nothing else does.
 */
object RemoteCommands {

    private const val TAG = "RemoteCommands"

    /**
     * Carry out [text] on behalf of [from], and return what the caregiver should be shown.
     *
     * [from] is the caregiver's display name as the relay knows it, not a number. Commands that need
     * a number -- `#BEL_TERUG`, which calls the asker back -- get one by looking the name up in her
     * own contact list, so the token names in the relay should match the names in her phone.
     */
    suspend fun run(context: Context, text: String, from: String): String {
        val number = numberFor(from)
        if (number == null) {
            Log.i(TAG, "no number known for a caregiver named like the relay's token; using the name")
        }
        val answer = runCatching { SmsReceiver.runRemoteCommands(context, text, number ?: from) }
            .onFailure { Log.w(TAG, "command failed: ${it.javaClass.simpleName}") }
            .getOrNull()
        return answer?.takeIf { it.isNotBlank() } ?: "?"
    }

    /**
     * Her contact list, matched on the name without its accents or its case, because the relay's
     * token names are typed by a person on a laptop and her contacts were typed by somebody else on
     * a phone, and one of them will have written Luis for Luís.
     */
    private suspend fun numberFor(name: String): String? {
        if (name.isBlank()) return null
        val wanted = ContactNames.folded(name)
        if (wanted.isEmpty()) return null
        val contacts = runCatching { LauncherApp.instance.database.contactDao().getAllSync() }
            .getOrDefault(emptyList())
        return contacts.firstOrNull { ContactNames.folded(it.name) == wanted }?.phoneNumber
            ?: contacts.firstOrNull { ContactNames.folded(it.name).startsWith(wanted) }?.phoneNumber
    }
}
