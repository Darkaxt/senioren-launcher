package com.seniorenlauncher.remote

import android.content.Context
import android.content.RestrictionsManager
import android.util.Log

/**
 * Where the relay is and the token that opens it.
 *
 * Written once, at provisioning, and then not writable again. That is the whole of the security
 * model for this file and it is deliberate: the phone is in the family's hands exactly once, when
 * it is being set up, and after that an intent arriving from anywhere must not be able to point her
 * phone at somebody else's server. Clearing it needs the app's data cleared, which needs the device
 * owner, which is the family.
 *
 * The token is a secret and never leaves this file: it goes into one HTTP header and is not logged,
 * not shown on any screen and not included in any reply.
 */
object RemoteConfig {

    private const val TAG = "RemoteConfig"
    private const val PREFS = "remote_channel"
    private const val KEY_URL = "url"
    private const val KEY_TOKEN = "token"

    /**
     * The managed-configuration keys. Familia writes exactly these two; they are a contract
     * between two apps, so they are spelled out here and in Familia's `Policies.setRelay` and
     * nowhere else.
     */
    private const val RESTRICTION_URL = "relay_url"
    private const val RESTRICTION_TOKEN = "relay_token"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun url(context: Context): String? = prefs(context).getString(KEY_URL, null)

    fun token(context: Context): String? = prefs(context).getString(KEY_TOKEN, null)

    fun isConfigured(context: Context): Boolean = !url(context).isNullOrBlank() && !token(context).isNullOrBlank()

    /**
     * Provision the channel. Refuses if it is already set, and refuses a URL that is not `wss://`.
     *
     * Plain `ws://` is rejected rather than merely discouraged. Her position and her phone's state
     * travel over this, and a token that opens her phone travels in the handshake; on carrier
     * networks and the Wi-Fi of a block of flats that is not something to leave to a setting.
     */
    fun provision(context: Context, url: String, token: String): Boolean {
        if (isConfigured(context)) {
            Log.w(TAG, "already provisioned; refusing to repoint the phone")
            return false
        }
        if (!url.startsWith("wss://")) {
            Log.w(TAG, "refusing a relay address that is not wss://")
            return false
        }
        if (token.length < 24) {
            Log.w(TAG, "refusing a token too short to be a secret")
            return false
        }
        prefs(context).edit().putString(KEY_URL, url).putString(KEY_TOKEN, token).apply()
        Log.i(TAG, "provisioned for $url")
        return true
    }

    /**
     * Take the address and the token from the device owner, if it has left them.
     *
     * This is the only way in. There is deliberately no broadcast receiver and no setting she or
     * anyone else can type: a token that opens her phone must not arrive through a component that
     * every app on the device can reach. Managed configuration can be written by exactly one
     * thing, the device owner, which is Familia, which is the family holding the phone on the
     * kitchen table before it goes to Spain.
     *
     * Safe to call on every launch. [provision] refuses the second write, so a restriction left in
     * place -- and it is left in place; clearing it is not how the mechanism works -- is read once
     * and then ignored for the life of the install.
     *
     * Returns true when this call is the one that provisioned the phone.
     */
    fun adoptManagedConfiguration(context: Context): Boolean {
        if (isConfigured(context)) return false
        val manager = context.getSystemService(Context.RESTRICTIONS_SERVICE) as? RestrictionsManager
        val restrictions = runCatching { manager?.applicationRestrictions }.getOrNull() ?: return false
        val url = restrictions.getString(RESTRICTION_URL).orEmpty()
        val token = restrictions.getString(RESTRICTION_TOKEN).orEmpty()
        if (url.isBlank() || token.isBlank()) return false
        Log.i(TAG, "the device owner has left a relay address; adopting it")
        return provision(context, url, token)
    }

    /** For maintenance, from a signed-in place only. Not reachable from an intent. */
    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
        Log.i(TAG, "channel cleared")
    }
}
