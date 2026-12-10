package com.seniorenlauncher.remote

import org.json.JSONObject

/**
 * The relay's wire format, as described in the relay's PROTOCOL.md, with no Android in it so it can
 * be tested.
 *
 * Kept separate from the socket on purpose: three codebases have to agree on these exact strings --
 * this launcher, the caregivers' app and the relay -- and a disagreement about a field name is the
 * kind of bug that only shows up on a phone in another country.
 */
object RemoteMessages {

    /** What the relay sent us. Anything unrecognised becomes [Unknown] rather than an exception. */
    sealed interface Incoming {
        data class Hello(val name: String, val pending: Int) : Incoming

        data class Command(val id: String, val text: String, val from: String) : Incoming

        /** The queue is empty; nothing more is coming unless a caregiver is still typing. */
        data object Drained : Incoming

        data class Error(val code: String, val message: String) : Incoming

        data class Unknown(val type: String) : Incoming
    }

    fun parse(frame: String): Incoming = try {
        val json = JSONObject(frame)
        when (val type = json.optString("t")) {
            "hello" -> Incoming.Hello(json.optString("name"), json.optInt("pending", 0))
            "cmd" -> Incoming.Command(
                id = json.optString("id"),
                text = json.optString("text"),
                from = json.optString("from"),
            )
            "drained" -> Incoming.Drained
            "error" -> Incoming.Error(json.optString("code"), json.optString("msg"))
            else -> Incoming.Unknown(type)
        }
    } catch (e: Exception) {
        Incoming.Unknown("unparseable")
    }

    fun ping(): String = JSONObject().put("t", "ping").toString()

    fun reply(id: String, text: String): String =
        JSONObject().put("t", "reply").put("id", id).put("text", text).toString()

    /**
     * The phone's state. Every field is optional except the timestamp, because a phone with no
     * location permission, no SIM or no fix must still be able to say that it is alive and at 12%.
     *
     * [quietRadius] is the church circle's radius when one is set at all, and [quiet] whether the
     * phone is inside it right now. Both are here so that a son opening the app sees what the
     * phone is actually doing rather than what he last asked it to do.
     */
    fun state(
        at: String,
        battery: Int? = null,
        charging: Boolean? = null,
        ringer: Int? = null,
        silent: Boolean? = null,
        dnd: String? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        accuracy: Int? = null,
        fixAgeSeconds: Long? = null,
        fall: Boolean? = null,
        fallSeconds: Int? = null,
        quietRadius: Int? = null,
        quiet: Boolean? = null,
    ): String = JSONObject().apply {
        put("t", "state")
        put("at", at)
        battery?.let { put("battery", it) }
        charging?.let { put("charging", it) }
        ringer?.let { put("ringer", it) }
        silent?.let { put("silent", it) }
        dnd?.let { put("dnd", it) }
        latitude?.let { put("lat", it) }
        longitude?.let { put("lon", it) }
        accuracy?.let { put("acc", it) }
        fixAgeSeconds?.let { put("fix_age", it) }
        fall?.let { put("fall", it) }
        fallSeconds?.let { put("fall_s", it) }
        quietRadius?.let { put("quiet_r", it) }
        quiet?.let { put("quiet", it) }
    }.toString()
}
