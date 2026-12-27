package com.seniorenlauncher.remote

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log

/**
 * The way to the app that installs new versions on this phone.
 *
 * The launcher cannot replace itself without a question on her screen; the phone's device owner can.
 * That app, signed with the same key, offers a provider under this name. The launcher only passes on
 * which versions a caregiver has approved, and reports how it stands.
 */
object PhoneUpdates {

    private const val TAG = "PhoneUpdates"
    private val PROVIDER = Uri.parse("content://com.seniorenlauncher.updates")

    /** The installer's own version, and what was approved last and became of it (null: there was nothing). */
    data class Installer(val code: Long, val name: String, val status: String?, val approved: String?)

    /** Null when there is no installer on this phone. */
    fun installer(context: Context): Installer? = call(context, "status", null)

    /** Pass on a decision, e.g. "1798400000 30 4". False when it was not understood or nobody took it. */
    fun approve(context: Context, versions: String): Boolean = call(context, "approve", versions)?.status != null

    private fun call(context: Context, method: String, arg: String?): Installer? {
        val answer: Bundle = runCatching { context.contentResolver.call(PROVIDER, method, arg, null) }
            .onFailure { Log.w(TAG, "the installer did not answer: ${it.javaClass.simpleName}") }
            .getOrNull() ?: return null
        return Installer(answer.getLong("code"), answer.getString("name").orEmpty(), answer.getString("status"), answer.getString("approved"))
    }
}
