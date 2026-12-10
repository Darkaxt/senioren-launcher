package com.seniorenlauncher.remote

import android.content.Context
import android.util.Log
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * One visit to the relay: connect, say how the phone is, do whatever is waiting, hang up.
 *
 * The phone does not hold this open. That is the central decision of the whole remote design and it
 * is the owner's: a socket kept alive around the clock costs battery on a phone whose owner cannot
 * be relied on to put it back on the charger, and the thing he actually needs -- reaching the phone
 * when she has silenced it by touching it everywhere -- is solved instead by an SMS that wakes it.
 * So there are exactly two reasons to be here: a caregiver rang the doorbell, or the quarter of an
 * hour is up.
 *
 * Everything this does is something she could be told about: it reports the phone's own state and
 * runs the same commands that already work over SMS. It does not read her messages and it does not
 * open the microphone or the camera.
 */
object RemoteChannel {

    private const val TAG = "RemoteChannel"

    /** How long to wait for the relay to answer at all before giving up on this visit. */
    private const val CONNECT_TIMEOUT_S = 15L

    /** The protocol's keepalive. The relay hangs up on silence after ninety seconds. */
    private const val PING_EVERY_MS = 45_000L

    /** Nothing may keep the phone awake longer than this, whatever the relay says. */
    private const val HARD_CAP_MS = 5L * 60 * 1000

    /** How long to wait for the relay to close after `bye`. An older relay never does. */
    private const val BYE_WAIT_MS = 5_000L

    /** Why we are connecting, which decides how long to hang about afterwards. */
    enum class Reason(val lingerMs: Long) {
        /**
         * A caregiver rang. Stay a while: he is at his phone right now, looking at an answer and
         * about to send the next thing. Every second of this window saves an SMS and a minute of
         * his time.
         */
        DOORBELL(120_000),

        /** The quarter hour. Say how the phone is, take anything waiting, go. */
        POLL(0),
    }

    private sealed interface Event {
        data class Frame(val text: String) : Event
        data class Closed(val reason: String) : Event
    }

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS) // The protocol's own ping, not OkHttp's.
            .build()
    }

    /**
     * Run one session. Returns the number of commands carried out, or null if the relay could not
     * be reached at all.
     *
     * Reaching the relay is allowed to fail quietly. There is no data connection in half the places
     * this phone goes, and a caregiver whose command did not land still has SMS, which is the
     * transport that does not depend on any of this.
     */
    suspend fun visit(context: Context, reason: Reason): Int? {
        val url = RemoteConfig.url(context)
        val token = RemoteConfig.token(context)
        if (url.isNullOrBlank() || token.isNullOrBlank()) {
            Log.i(TAG, "no relay configured; nothing to do")
            return null
        }

        val events = Channel<Event>(Channel.UNLIMITED)
        val request = Request.Builder()
            .url(url)
            // The token goes in a header and nowhere else: never in the URL, where a proxy would
            // write it to an access log that outlives the family.
            .header("Authorization", "Bearer $token")
            .build()

        var socket: WebSocket? = null
        var carried = 0
        var connected = false
        try {
            socket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.i(TAG, "relay accepted the handshake")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    events.trySend(Event.Frame(text))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reasonText: String) {
                    events.trySend(Event.Closed("closed $code $reasonText"))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    // Deliberately terse. A failure here is a phone in a dead spot far more often
                    // than it is a bug, and the stack trace of a DNS timeout is noise.
                    val status = response?.code?.let { " (http $it)" } ?: ""
                    events.trySend(Event.Closed("${t.javaClass.simpleName}$status"))
                }
            })

            socket.send(PhoneState.asJson(context))

            // A plain val, so the frame handler below can use it without a smart cast.
            val live: WebSocket = socket
            val deadline = System.currentTimeMillis() + HARD_CAP_MS
            var leaveAt = deadline
            // When the last command or photo was carried out, plus the time he is given to send
            // the next one. `drained` must not cut that short: it follows the queued commands at
            // once, and on a quarter-hour visit its linger is zero.
            var busyUntil = 0L
            var drained = false

            /** One frame from the relay. Returns false when the relay has hung up. */
            suspend fun handle(event: Event): Boolean {
                when (event) {
                    is Event.Closed -> {
                        if (!connected) Log.i(TAG, "relay unreachable: ${event.reason}")
                        else Log.i(TAG, "relay hung up: ${event.reason}")
                        return false
                    }
                    is Event.Frame -> when (val message = RemoteMessages.parse(event.text)) {
                        is RemoteMessages.Incoming.Hello -> {
                            connected = true
                            Log.i(TAG, "connected as ${message.name}, ${message.pending} waiting")
                        }
                        is RemoteMessages.Incoming.Command -> {
                            connected = true
                            carried++
                            Log.i(TAG, "carrying out a command from ${message.from}")
                            val answer = RemoteCommands.run(context, message.text, message.from)
                            live.send(RemoteMessages.reply(message.id, answer))
                            // And what the phone looks like now that it has been done. Half the
                            // commands change something the caregivers' screen shows -- the ring
                            // volume, the church circle, the fall countdown -- and without this
                            // the screen would go on showing the old value until the next poll,
                            // a quarter of an hour of a son doubting whether it worked.
                            live.send(PhoneState.asJson(context))
                            // He is clearly still there, so start the window again.
                            busyUntil = System.currentTimeMillis() + maxOf(reason.lingerMs, 15_000)
                            leaveAt = busyUntil
                        }
                        is RemoteMessages.Incoming.Photo -> {
                            connected = true
                            carried++
                            Log.i(TAG, "setting a contact photo from ${message.from}")
                            val answer = ContactMaintenance.setPhoto(context, message.contact, message.jpeg)
                            live.send(RemoteMessages.reply(message.id, answer))
                            live.send(PhoneState.asJson(context))
                            busyUntil = System.currentTimeMillis() + maxOf(reason.lingerMs, 15_000)
                            leaveAt = busyUntil
                        }
                        is RemoteMessages.Incoming.Drained -> {
                            drained = true
                            leaveAt = maxOf(busyUntil, System.currentTimeMillis() + reason.lingerMs)
                            if (leaveAt <= System.currentTimeMillis()) Log.i(TAG, "nothing waiting; leaving")
                        }
                        is RemoteMessages.Incoming.Error ->
                            Log.w(TAG, "relay refused something: ${message.code} ${message.message}")
                        is RemoteMessages.Incoming.Unknown ->
                            Log.w(TAG, "relay said something we do not understand: ${message.type}")
                    }
                }
                return true
            }

            while (System.currentTimeMillis() < minOf(deadline, leaveAt)) {
                val wait = minOf(PING_EVERY_MS, minOf(deadline, leaveAt) - System.currentTimeMillis())
                val event = withTimeoutOrNull(wait) { events.receive() }
                if (event == null) {
                    live.send(RemoteMessages.ping())
                    continue
                }
                if (!handle(event)) return if (connected) carried else null
            }
            if (!drained) Log.i(TAG, "leaving on the clock rather than on the relay's word")

            // Say goodbye rather than just hanging up. A caregiver may have sent something in the
            // very moment the window closed; after `bye` the relay queues it (and his app rings
            // the doorbell), and whatever it had already forwarded arrives before its close, so it
            // is carried out here instead of being lost without an answer.
            live.send(RemoteMessages.bye())
            val goodbyeUntil = System.currentTimeMillis() + BYE_WAIT_MS
            while (System.currentTimeMillis() < goodbyeUntil) {
                val event = withTimeoutOrNull(goodbyeUntil - System.currentTimeMillis()) { events.receive() } ?: break
                if (!handle(event)) break
            }
            return if (connected) carried else null
        } catch (e: Exception) {
            Log.w(TAG, "visit failed: ${e.javaClass.simpleName}")
            return if (connected) carried else null
        } finally {
            runCatching { socket?.close(1000, "done") }
            events.close()
        }
    }
}
