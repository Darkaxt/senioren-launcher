package com.seniorenlauncher.remote

import org.json.JSONArray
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

        /** A contact photo from a caregiver: a JPEG, base64, for the saved contact [contact]. */
        data class Photo(val id: String, val contact: Long, val jpeg: String, val from: String) : Incoming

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
            "photo" -> Incoming.Photo(
                id = json.optString("id"),
                contact = json.optLong("contact", -1),
                jpeg = json.optString("jpeg"),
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

    /** The phone is leaving: the relay queues whatever comes after this and closes. */
    fun bye(): String = JSONObject().put("t", "bye").toString()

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
        versions: Versions = Versions(),
        lists: Lists? = null,
    ): String {
        val base = stateObject(
            at, battery, charging, ringer, silent, dnd, latitude, longitude, accuracy, fixAgeSeconds,
            fall, fallSeconds, quietRadius, quiet,
        ).also { versions.putInto(it) }
        if (lists == null) return base.toString()
        // The relay refuses a state larger than a frame, and a refused state is a phone that looks
        // dead. So the least needed list goes first: the address book, then the alarms.
        val attempts = listOf(
            lists,
            lists.copy(book = null),
            lists.copy(book = null, alarms = null),
        )
        for (attempt in attempts) {
            val text = JSONObject(base.toString()).also { attempt.putInto(it) }.toString()
            if (text.toByteArray().size <= STATE_LIMIT) return text
        }
        return base.toString()
    }

    /** What the relay accepts in one frame, with a little room to spare. */
    const val STATE_LIMIT = 8000

    /** What runs on the phone, and how the last approved update stands. See PROTOCOL.md, "Updates". */
    data class Versions(
        val app: Long? = null,
        val appName: String? = null,
        val installer: Long? = null,
        val installerName: String? = null,
        val update: String? = null,
        val approved: String? = null,
    ) {
        fun putInto(json: JSONObject) {
            app?.let { json.put("app", it) }
            appName?.let { json.put("app_n", it) }
            installer?.let { json.put("fam", it) }
            installerName?.let { json.put("fam_n", it) }
            update?.let { json.put("upd", it) }
            approved?.let { json.put("upd_v", it) }
        }
    }

    data class Contact(
        val id: Long,
        val name: String,
        val number: String,
        val sos: Boolean,
        val command: Boolean,
        val order: Int,
        val photo: String?,
    )

    data class Alarm(val id: Long, val hour: Int, val minute: Int, val label: String, val on: Boolean)

    /** One entry of the phone's address book that is not one of her saved contacts. */
    data class BookEntry(val name: String, val number: String)

    /** The maintenance lists of docs/REMOTE_MAINTENANCE.md, as the state carries them. */
    data class Lists(
        val contacts: List<Contact>,
        /** Null when it was left out to fit the frame: the caregivers then keep what they had. */
        val book: List<BookEntry>?,
        val blocked: List<String>,
        val alarms: List<Alarm>?,
    ) {
        fun putInto(json: JSONObject) {
            json.put("contacts", JSONArray().apply {
                contacts.take(30).forEach { c ->
                    put(JSONObject().apply {
                        put("id", c.id)
                        put("n", c.name.take(40))
                        put("p", c.number.take(20))
                        put("sos", c.sos)
                        put("cmd", c.command)
                        put("o", c.order)
                        c.photo?.let { put("ph", it) }
                    })
                }
            })
            if (book != null) json.put("book", JSONArray().apply {
                book.take(30).forEach { put(JSONObject().put("n", it.name.take(40)).put("p", it.number.take(20))) }
            })
            json.put("blocked", JSONArray().apply { blocked.take(20).forEach { put(it.take(20)) } })
            if (alarms != null) json.put("alarms", JSONArray().apply {
                alarms.take(10).forEach { a ->
                    put(
                        JSONObject().put("id", a.id).put("h", a.hour).put("m", a.minute)
                            .put("l", a.label.take(30)).put("on", a.on),
                    )
                }
            })
        }
    }

    private fun stateObject(
        at: String,
        battery: Int?,
        charging: Boolean?,
        ringer: Int?,
        silent: Boolean?,
        dnd: String?,
        latitude: Double?,
        longitude: Double?,
        accuracy: Int?,
        fixAgeSeconds: Long?,
        fall: Boolean?,
        fallSeconds: Int?,
        quietRadius: Int?,
        quiet: Boolean?,
    ): JSONObject = JSONObject().apply {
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
    }
}
