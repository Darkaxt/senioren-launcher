package com.seniorenlauncher.service

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CallLog
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.QuickContact
import com.seniorenlauncher.util.ContactNames
import com.seniorenlauncher.util.Speaker
import com.seniorenlauncher.voice.VoiceCommand
import com.seniorenlauncher.voice.VoiceCommandParser
import com.seniorenlauncher.voice.VoiceListener
import com.seniorenlauncher.weather.WeatherAdvice
import com.seniorenlauncher.weather.WeatherToday
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What she sees and can press while the flip cover is shut.
 *
 * The cover leaves a window over the top 547 pixels of the screen and four moulded domes that
 * press the touchscreen lower down, under the opaque part. emporia's own cover screen keeps the
 * two call domes -- green answers, red rejects -- and we deliberately do not touch them: that is
 * the one interaction that must never fail, and leaving it entirely with emporia means no code of
 * ours can break it.
 *
 * We take only the two domes she would never use, the torch and the camera, and the window area,
 * which emporia fills with a pale clock she cannot read. Each of our windows covers just its own
 * dome; a touch outside their bounds falls straight through to emporia's activity underneath.
 *
 * The domes are translucent, so whatever is drawn on the screen underneath shines through them.
 * Taking a dome therefore means drawing its picture too: ours show a loudspeaker and a microphone
 * over emporia's torch and camera, which would otherwise still be what she sees.
 *
 *     y  0..547    our content  (clock, last caller)
 *     y  776..882  our top dome      -> loudspeaker, reads the screen aloud
 *     y  876..961  emporia           -> answer / reject, untouched
 *     y  972..1066 our bottom dome   -> microphone, listens for a voice command
 *
 * A WhatsApp call is the exception. emporia's screen knows nothing about it, so its two call domes
 * do nothing, and while one lasts we lay our own green and red over them. See [showCall].
 */
object CoverOverlay {

    private const val TAG = "CoverOverlay"

    /** The cut-out shows the top 547 px of a 720x1440 panel. Measured on the handset. */
    private const val WINDOW_H = 547

    private const val TOP_DOME_CY = 824
    private const val BOTTOM_DOME_CY = 1014
    /**
     * How wide the two dome windows are.
     *
     * Widened from 220 after the owner pressed a dome through the shut cover and the press missed
     * the window, reached the launcher behind it and was read as the cover having been opened. 250
     * is as wide as it can go: it leaves two pixels between its right edge and emporia's reject
     * glyph at x 487, which she needs to see and press while the phone is ringing.
     *
     * The widening is margin, not the fix. A touch landing anywhere on the glass during a fall
     * countdown calls the alarm off, because no width measured here can be trusted against her
     * hands.
     */
    private const val DOME_W = 250

    /**
     * How much of emporia's screen each dome window blacks out.
     *
     * This is not the dome aperture; it is the whole of emporia's own button. Its glyph is only
     * about ninety pixels tall, but it sits on a filled circle 190 pixels tall, and masking the
     * glyph alone left two blue arcs showing above and below ours -- which is what the owner saw
     * and asked about. Measured on the handset: emporia's torch button spans x 278..441, y 729..918
     * and its camera button the same width about y 919..1109.
     *
     * 190 is also exactly the distance between the two dome centres, so the two masks meet without
     * overlapping and nothing of emporia's is left between them. The width stays at [DOME_W], which
     * already clears both circles and still leaves emporia's answer glyph (x 179..200) and its
     * reject glyph (x 487..572) untouched, because she needs to see those while it rings.
     *
     * The second reason for the larger mask is touch, not paint: whatever is not covered is
     * emporia's button and is pressable. That is how the torch came on in the first place.
     */
    private const val DOME_MASK_H = 190

    /**
     * The dome apertures themselves -- what the moulded plastic actually lets through, and so the
     * only thing the glyph may be sized from. Measured on the handset: aperture y 776..872 above
     * and y 972..1056 below.
     */
    private const val TOP_DOME_H = 96
    private const val BOTTOM_DOME_H = 84

    /**
     * How far below the dome centre the glyph is drawn. The centres were taken from emporia's own
     * hit targets, but seen through the moulded plastic the glyphs sat high in the aperture; the
     * owner asked for about ten pixels.
     *
     * Only what we paint moves. The window itself is pinned to emporia's button and may not budge,
     * or the thing it is there to cover comes back out from under one of its edges.
     */
    private const val DOME_DROP = 10

    /**
     * The two call domes, taken only during a WhatsApp call. Each window runs from the edge of the
     * panel to the edge of the middle domes, so a press off the centre of the dome still counts.
     */
    private const val CALL_DOME_CY = 918
    private const val CALL_DOME_W = 235
    private const val CALL_DOME_H = 240
    private const val CALL_PRESS_GAP_MS = 1_500L

    private var content: View? = null
    private var topDome: View? = null
    private var bottomDome: View? = null
    private var answerDome: View? = null
    private var hangUpDome: View? = null
    private var lastCallPress = 0L
    private var clockView: TextView? = null
    private var callerView: TextView? = null
    private var statusView: TextView? = null
    private var tickReceiver: BroadcastReceiver? = null
    private var missed: Missed? = null
    private var contacts: List<QuickContact> = emptyList()
    private var voiceBusy = false
    /** Counts up with every spoken cue that something waits for, so a late one is recognised. */
    private var voiceTurn = 0
    private val main = Handler(Looper.getMainLooper())

    /**
     * Whatever is waiting to change what the cover shows: the clock coming back, a cue that never
     * reported itself done. Dropped whenever something new takes the cover over, and kept apart
     * from [main] so that dropping it never loses a call, a fall or a reminder on its way in.
     */
    private val later = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var weatherJob: Job? = null

    /** A weather answer younger than this is reused rather than fetched again. */
    private const val WEATHER_FRESH_MS = 60 * 60 * 1000L

    /**
     * How long an answer stays on the cover before the clock comes back. Deliberately long: she
     * reads slowly, and the point of showing it at all is that she also hears poorly, so the words
     * have to outlast the sentence that spoke them.
     */
    private const val ANSWER_LINGER_MS = 8_000L

    /**
     * How long to wait for the engine to finish saying "dime" before listening anyway. The callback
     * is the real signal; some engines never report an utterance done, and a microphone that never
     * opens is worse than one that opens over the tail of a word.
     */
    private const val PROMPT_FALLBACK_MS = 2_500L

    /**
     * What the whole panel is doing, as a colour.
     *
     * The owner asked for this and it is the right signal: at severe low vision a block
     * of colour filling the cover window carries across the room, while the words on it do not.
     * Yellow is her turn to speak, green is the phone doing what she asked, red is it having
     * failed. The text colour goes with the background, black on the two light ones.
     */
    private enum class Tone(val background: Int, val text: Int) {
        CALM(Color.BLACK, Color.WHITE),
        LISTENING(Color.parseColor("#FFD400"), Color.BLACK),
        WORKING(Color.parseColor("#00C853"), Color.BLACK),
        FAILED(Color.parseColor("#D50000"), Color.WHITE),
        /** Something for her to read and answer: a reminder, a medicine, a family message. */
        ALERT(Color.WHITE, Color.BLACK),
    }

    val isShowing: Boolean get() = content != null

    fun show(context: Context) {
        if (isShowing) return
        val app = context.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return

        try {
            content = buildContent(app).also { wm.addView(it, contentParams()) }
            topDome = buildDome(app, CoverDomeGlyph.Kind.SPEAKER, TOP_DOME_H) { onTopDome(app) }
                .also { wm.addView(it, domeParams(TOP_DOME_CY)) }
            bottomDome = buildDome(app, CoverDomeGlyph.Kind.MICROPHONE, BOTTOM_DOME_H) { onBottomDome(app) }
                .also { wm.addView(it, domeParams(BOTTOM_DOME_CY)) }
        } catch (e: Exception) {
            // A refused overlay must not take the launcher down with it; emporia's cover screen
            // is still there underneath, so she is never left with a blank cover.
            Log.e(TAG, "could not show the cover overlay", e)
            hide(app)
            return
        }

        refresh(app)
        // A reminder that was already up when the cover was shut goes straight onto it.
        val pending = alertText
        if (pending != null && fallSeconds == null) showStatus(pending, Tone.ALERT)
        if (appCall != null) presentCall(app)
        tickReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) = refresh(app)
        }.also { app.registerReceiver(it, IntentFilter(Intent.ACTION_TIME_TICK)) }
    }

    fun hide(context: Context) {
        val app = context.applicationContext
        val wm = app.getSystemService(WindowManager::class.java)
        tickReceiver?.let { runCatching { app.unregisterReceiver(it) } }
        tickReceiver = null
        later.removeCallbacksAndMessages(null)
        VoiceListener.release()
        voiceBusy = false
        for (view in listOfNotNull(content, topDome, bottomDome)) {
            runCatching { wm?.removeView(view) }
        }
        removeCallDomes(app)
        content = null; topDome = null; bottomDome = null
        clockView = null; callerView = null; statusView = null
        Speaker.stop()
    }

    // ---- the window area ------------------------------------------------------------------

    private fun buildContent(context: Context): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            // Plain black behind plain white: the highest contrast the panel can produce, and
            // what she can actually resolve through the cover window.
            setBackgroundColor(Color.BLACK)
            setPadding(24, 8, 24, 8)
        }
        clockView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 170f)
            includeFontPadding = false
            gravity = Gravity.CENTER
        }
        callerView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 62f)
            gravity = Gravity.CENTER
            maxLines = 2
        }
        statusView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 86f)
            gravity = Gravity.CENTER
            maxLines = 4
            visibility = View.GONE
        }
        root.addView(clockView)
        root.addView(callerView)
        root.addView(statusView)
        return root
    }

    private fun refresh(context: Context) {
        clockView?.text = SimpleDateFormat("HH:mm", Locale("es", "ES")).format(Date())
        val call = missed
        // Shown only when there is one. A line reading "no missed calls" would sit under her clock
        // all day telling her nothing, on a window with room for about three words.
        callerView?.text =
            if (call == null) {
                ""
            } else {
                context.getString(R.string.cover_missed_from, ContactNames.shown(call.who), shownAgo(context, call))
            }
        callerView?.setTextColor(Color.parseColor("#FF6B6B"))
    }

    /** Called from a background thread; the views are updated on the next tick or show. */
    fun setMissed(call: Missed?) {
        missed = call
    }

    /** "hace 23 minutos", for the sentence the dome speaks. */
    private fun spokenAgo(context: Context, call: Missed): String =
        when (val ago = agoOf(System.currentTimeMillis() - call.whenMillis)) {
            is Ago.Moment -> context.getString(R.string.cover_ago_moment)
            is Ago.Minutes ->
                if (ago.n == 1) context.getString(R.string.cover_ago_minute)
                else context.getString(R.string.cover_ago_minutes, ago.n)
            is Ago.Hours ->
                if (ago.n == 1) context.getString(R.string.cover_ago_hour)
                else context.getString(R.string.cover_ago_hours, ago.n)
            is Ago.Days ->
                if (ago.n == 1) context.getString(R.string.cover_ago_day)
                else context.getString(R.string.cover_ago_days, ago.n)
        }

    /** "HACE 23 MIN", for the three words that fit in the cover window. */
    private fun shownAgo(context: Context, call: Missed): String =
        when (val ago = agoOf(System.currentTimeMillis() - call.whenMillis)) {
            is Ago.Moment -> context.getString(R.string.cover_ago_short_moment)
            is Ago.Minutes -> context.getString(R.string.cover_ago_short_minutes, ago.n)
            is Ago.Hours -> context.getString(R.string.cover_ago_short_hours, ago.n)
            is Ago.Days -> context.getString(R.string.cover_ago_short_days, ago.n)
        }

    /**
     * Her contact list, read on the same background pass as the last call. Held here because a
     * voice command has to be answered in the moment: going to the database after she has already
     * spoken adds a wait to the one interaction that must feel immediate.
     */
    fun setContacts(list: List<QuickContact>) {
        contacts = list
    }

    /**
     * The seconds left on a detected fall, or null when there is nothing to call off.
     *
     * Kept here as well as in [FallAlarm] because every other thing the cover shows is allowed to
     * be replaced by the next one, and this one is not: the clock coming back over a countdown
     * would take away the only way she has of saying she is all right.
     */
    @Volatile
    private var fallSeconds: Int? = null

    /** Put the countdown on the cover, in red, over whatever was there. */
    fun showFall(context: Context, left: Int) {
        fallSeconds = left
        main.post {
            if (fallSeconds == null) return@post
            // Anything already waiting to put the clock back would wipe this off the panel.
            later.removeCallbacksAndMessages(null)
            // A command she was giving is dropped, but not with Speaker.stop(): by now it is the
            // countdown that is speaking.
            stopListening()
            syncCall(context.applicationContext)
            showStatus(context.getString(R.string.cover_fall_countdown, left), Tone.FAILED)
        }
    }

    /** She called it off, or it has run out. Either way the cover goes back to being a clock. */
    fun clearFall() {
        if (fallSeconds == null) return
        fallSeconds = null
        main.post {
            content?.let { syncCall(it.context) }
            showClock()
        }
    }

    /** The reminder on the cover, or null. Only a fall countdown goes over it. */
    @Volatile
    private var alertText: String? = null
    @Volatile
    private var alertAck: (() -> Unit)? = null

    /**
     * Put a reminder on the cover until she answers it.
     *
     * With the cover shut the launcher's reminder screen is veiled and its button is under the
     * opaque plastic, so a reminder that only lived there was a voice from a phone she could not
     * answer without opening it. It goes in the window instead, and either dome answers it, the
     * same as the green button. Either, not one: she cannot tell the two bumps apart by sight.
     */
    fun showAlert(context: Context, text: String, onAck: () -> Unit) {
        alertText = text
        alertAck = onAck
        main.post {
            if (alertText == null || fallSeconds != null || appCall != null) return@post
            // Anything already waiting to put the clock back would wipe this off the panel.
            later.removeCallbacksAndMessages(null)
            voiceBusy = false
            showStatus(text, Tone.ALERT)
        }
    }

    /** The reminder is gone, answered or timed out. The cover goes back to being a clock. */
    fun clearAlert() {
        if (alertText == null) return
        alertText = null
        alertAck = null
        main.post { showClock() }
    }

    /** A dome press while a reminder is up answers it. True when there was one to answer. */
    private fun acknowledgeAlert(): Boolean {
        val ack = alertAck ?: return false
        alertText = null
        alertAck = null
        main.post {
            ack()
            showClock()
        }
        return true
    }

    // ---- a WhatsApp call -------------------------------------------------------------------

    /** A call in another app. [answer] is null once it has been answered. */
    class AppCall(val who: String?, val answer: PendingIntent?, val hangUp: PendingIntent?)

    @Volatile
    private var appCall: AppCall? = null

    /**
     * Whether our green and red may lie over emporia's. Never while the phone itself has a call,
     * also one still being checked: then emporia's domes are the ones that answer it. Nor during a
     * fall countdown, when a press anywhere means she is all right.
     */
    private fun wantsCallDomes(): Boolean =
        isShowing && appCall != null && fallSeconds == null && !SeniorInCallService.isBusy

    /** A phone call has come or gone. */
    fun phoneCallsChanged(context: Context) {
        val app = context.applicationContext
        main.post {
            syncCall(app)
            if (appCall != null) showClock()
        }
    }

    /** Name the caller on the cover and make the green and red domes answer and hang up. */
    fun showCall(context: Context, call: AppCall) {
        val app = context.applicationContext
        appCall = call
        main.post { if (isShowing && appCall != null) presentCall(app) }
    }

    /** The call is over, or nobody answered it. The call domes go back to emporia. */
    fun clearCall(context: Context) {
        if (appCall == null) return
        val app = context.applicationContext
        appCall = null
        main.post {
            if (appCall != null) return@post
            syncCall(app)
            showClock()
        }
    }

    private fun presentCall(context: Context) {
        if (voiceBusy) stopVoice(context)
        syncCall(context)
        showClock()
    }

    /** Lay the two call domes down or take them up, whichever is right now. */
    private fun syncCall(context: Context) {
        if (!wantsCallDomes()) {
            removeCallDomes(context)
            return
        }
        if (answerDome != null) return
        val wm = context.getSystemService(WindowManager::class.java) ?: return
        try {
            answerDome = buildCallDome(context, Tone.WORKING.background) { appCall?.answer }
                .also { wm.addView(it, callDomeParams(Gravity.START)) }
            hangUpDome = buildCallDome(context, Tone.FAILED.background) { appCall?.hangUp }
                .also { wm.addView(it, callDomeParams(Gravity.END)) }
        } catch (e: Exception) {
            Log.e(TAG, "could not take the call domes", e)
            removeCallDomes(context)
        }
    }

    private fun showCallStatus(context: Context) {
        val call = appCall ?: return
        val name = call.who?.let { ContactNames.shown(it) }
        val text = when {
            call.answer == null -> name ?: context.getString(R.string.cover_call_talking)
            name == null -> context.getString(R.string.cover_call_unknown)
            else -> context.getString(R.string.cover_call_from, name)
        }
        showStatus(text, Tone.WORKING)
    }

    private fun removeCallDomes(context: Context) {
        val wm = context.getSystemService(WindowManager::class.java)
        for (view in listOfNotNull(answerDome, hangUpDome)) runCatching { wm?.removeView(view) }
        answerDome = null; hangUpDome = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCallDome(context: Context, colour: Int, action: () -> PendingIntent?): View =
        View(context).apply {
            setBackgroundColor(colour)
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) pressCall(context, action())
                true
            }
        }

    private fun pressCall(context: Context, action: PendingIntent?) {
        if (action == null || !wantsCallDomes()) return
        // One press of a stiff dome can land as two touches.
        val now = SystemClock.elapsedRealtime()
        if (now - lastCallPress < CALL_PRESS_GAP_MS) return
        lastCallPress = now
        try {
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                @Suppress("DEPRECATION")
                options.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                )
            }
            action.send(context, 0, null, null, null, null, options.toBundle())
            Log.i(TAG, "call dome pressed")
        } catch (e: Exception) {
            Log.e(TAG, "the call dome did nothing", e)
        }
    }

    private fun callDomeParams(side: Int) = baseParams().apply {
        width = CALL_DOME_W
        height = CALL_DOME_H
        gravity = Gravity.TOP or side
        x = 0
        y = CALL_DOME_CY - CALL_DOME_H / 2
    }

    // ---- the two domes we take ------------------------------------------------------------

    /**
     * The speaker dome: the hour, and then whether anybody has tried to reach her.
     *
     * The second half is always said, including when the answer is no. Silence would be ambiguous
     * -- she cannot tell a phone with nothing to report from a phone that did not hear the press --
     * and the owner asked for the explicit "no tienes ninguna llamada perdida".
     */
    private fun onTopDome(context: Context) {
        if (fallSeconds != null) {
            // Either dome, not one of them. She has severe low vision and has just
            // fallen, or thinks she has; a wrong guess between two bumps she cannot see must not
            // be what sends her sons a message.
            FallAlarm.cancel(context, "cover dome")
            return
        }
        if (appCall != null) return
        if (acknowledgeAlert()) return

        val spoken = StringBuilder(context.getString(R.string.cover_spoken_time, clockView?.text ?: ""))
        spoken.append(" ")
        val call = missed
        spoken.append(
            when {
                call == null -> context.getString(R.string.cover_spoken_no_missed)
                call.count == 1 ->
                    context.getString(R.string.cover_spoken_missed_one, call.who, spokenAgo(context, call))
                else -> context.getString(
                    R.string.cover_spoken_missed_many, call.count, call.who, spokenAgo(context, call)
                )
            }
        )
        Speaker.say(spoken.toString())

        // Then the day ahead in one sentence, queued behind the hour so it never cuts it off. A
        // recent answer is used at once; otherwise it is fetched while the hour is being said, and
        // simply left out if the network does not answer.
        val app = context.applicationContext
        val fresh = WeatherToday.cached(WEATHER_FRESH_MS)
        if (fresh != null) {
            Speaker.say(WeatherAdvice.brief(app, fresh), interrupt = false)
        } else {
            weatherJob?.cancel()
            weatherJob = scope.launch {
                WeatherToday.fetch(app)?.let { Speaker.say(WeatherAdvice.brief(app, it), interrupt = false) }
            }
        }
    }

    /**
     * The microphone dome: press, be asked, say what you want.
     *
     * One press, one command, then it stops. The alternative, a wake word, would mean the phone
     * listening all day for a woman who sets it down anywhere, and she asked for a button.
     *
     * Everything is said and shown, because she has severe low vision and also hears
     * poorly, so neither channel can be relied on alone.
     */
    private fun onBottomDome(context: Context) {
        if (fallSeconds != null) {
            // Either dome, not one of them. She has severe low vision and has just
            // fallen, or thinks she has; a wrong guess between two bumps she cannot see must not
            // be what sends her sons a message.
            FallAlarm.cancel(context, "cover dome")
            return
        }
        if (appCall != null) return
        if (acknowledgeAlert()) return

        if (voiceBusy) {
            // A second press is her way out of it. A microphone she cannot close is a trap.
            stopVoice(context)
            return
        }
        if (!VoiceListener.isAvailable(context)) {
            answer(
                context,
                R.string.cover_voice_unavailable,
                R.string.cover_voice_unavailable_spoken,
                Tone.FAILED
            )
            return
        }

        voiceBusy = true
        // The end of an earlier answer would put the clock over this question.
        later.removeCallbacksAndMessages(null)
        showStatus(context.getString(R.string.cover_voice_prompt), Tone.LISTENING)
        // Said first and listened for afterwards, never both at once: at the accessibility volume
        // this speaks at, the microphone hears the phone saying "dime" and nothing else.
        sayThen(context.getString(R.string.cover_voice_prompt_spoken)) { beginListening(context) }
    }

    /**
     * Say [text], then do [next] once: when it has been said, or after a while if the engine never
     * reports it. A press since then has made this somebody else's turn, and [next] is dropped.
     */
    private fun sayThen(text: String, next: () -> Unit) {
        val turn = ++voiceTurn
        val go = object : Runnable {
            override fun run() {
                later.removeCallbacks(this)
                if (!voiceBusy || turn != voiceTurn) return
                voiceTurn++
                next()
            }
        }
        later.postDelayed(go, PROMPT_FALLBACK_MS)
        Speaker.say(text, onDone = go::run)
    }

    private fun beginListening(context: Context) {
        showStatus(context.getString(R.string.cover_voice_listening), Tone.LISTENING)
        (bottomDome as? CoverDomeGlyph)?.active = true
        VoiceListener.start(context) { event ->
            when (event) {
                is VoiceListener.Event.Listening -> Unit
                is VoiceListener.Event.Heard -> {
                    (bottomDome as? CoverDomeGlyph)?.active = false
                    act(context, VoiceCommandParser.parse(event.transcript, contacts))
                }
                is VoiceListener.Event.Failed -> {
                    (bottomDome as? CoverDomeGlyph)?.active = false
                    if (event.heardNothing) {
                        answer(
                            context,
                            R.string.cover_voice_heard_nothing,
                            R.string.cover_voice_heard_nothing_spoken,
                            Tone.FAILED
                        )
                    } else {
                        answer(
                            context,
                            R.string.cover_voice_unavailable,
                            R.string.cover_voice_unavailable_spoken,
                            Tone.FAILED
                        )
                    }
                }
            }
        }
    }

    private fun act(context: Context, command: VoiceCommand) {
        when (command) {
            is VoiceCommand.Time -> {
                voiceBusy = false
                // The hour on green, saying itself: the same answer in both channels, and the
                // colour tells her across the room that it did what she asked.
                showStatus(clockView?.text?.toString().orEmpty(), Tone.WORKING)
                onTopDome(context)
                later.postDelayed({ showClock() }, ANSWER_LINGER_MS)
            }

            is VoiceCommand.Weather -> {
                // Green while it looks, then the temperature and the sky on the cover and the whole
                // answer said aloud: what the day will be like, the numbers, what to do about it.
                showStatus(context.getString(R.string.cover_voice_weather_looking), Tone.WORKING)
                val app = context.applicationContext
                weatherJob?.cancel()
                weatherJob = scope.launch {
                    val today = WeatherToday.cached(WEATHER_FRESH_MS) ?: WeatherToday.fetch(app)
                    if (today == null) {
                        answer(app, R.string.cover_voice_weather_failed, R.string.cover_voice_weather_failed_spoken, Tone.FAILED)
                        return@launch
                    }
                    voiceBusy = false
                    showStatus(WeatherAdvice.shown(app, today), Tone.WORKING)
                    Speaker.say(WeatherAdvice.spoken(app, today)) {
                        later.postDelayed({ showClock() }, ANSWER_LINGER_MS)
                    }
                }
            }

            is VoiceCommand.Call -> {
                val who = command.contact.name
                showStatus(context.getString(R.string.cover_voice_calling, ContactNames.shown(who)), Tone.WORKING)
                // Said before dialling, not after: the call screen takes the cover over, and this
                // sentence is her only confirmation that it understood the right name.
                sayThen(context.getString(R.string.cover_voice_calling_spoken, who)) {
                    voiceBusy = false
                    placeCall(context, command.contact.phoneNumber)
                }
            }

            is VoiceCommand.Ambiguous -> answer(
                context,
                R.string.cover_voice_which_one,
                R.string.cover_voice_which_one_spoken,
                Tone.LISTENING,
                name = command.contacts.joinToString(", ") { it.name },
            )

            is VoiceCommand.Unknown -> answer(
                context,
                R.string.cover_voice_not_understood,
                R.string.cover_voice_not_understood_spoken,
                Tone.FAILED
            )
        }
    }

    private fun placeCall(context: Context, number: String) {
        showClock()
        // Somebody may have rung while it was saying the name.
        if (SeniorInCallService.isBusy) return
        try {
            context.startActivity(
                Intent(Intent.ACTION_CALL, Uri.parse("tel:$number"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Log.e(TAG, "could not place the call", e)
            answer(
                context,
                R.string.cover_voice_call_failed,
                R.string.cover_voice_call_failed_spoken,
                Tone.FAILED
            )
        }
    }

    private fun stopVoice(context: Context) {
        stopListening()
        Speaker.stop()
        later.removeCallbacksAndMessages(null)
        showClock()
    }

    private fun stopListening() {
        if (voiceBusy) VoiceListener.cancel()
        weatherJob?.cancel()
        (bottomDome as? CoverDomeGlyph)?.active = false
        voiceBusy = false
    }

    /**
     * Say it and show it, then give her the clock back.
     *
     * The shown and the spoken wording are separate resources on purpose. What is shown is upper
     * case and unaccented so it can be read through the cover window; read aloud, that same string
     * comes out wrong, because a Spanish engine handed OIDO with no accent stresses the diphthong
     * and says something that is not the word. Everything spoken goes through its own sentence.
     */
    /**
     * Show one sentence and say another.
     *
     * [name] is the only thing either sentence ever carries, and it is carried twice over: the
     * written line gets it without its accents, because the cover window is three words wide and
     * she has severe low vision, while the spoken line gets it as actually spelled, because
     * the speech engine says "Luis" for a name written Luis.
     */
    private fun answer(context: Context, shown: Int, spoken: Int, tone: Tone, name: String? = null) {
        voiceBusy = false
        showStatus(
            if (name == null) context.getString(shown) else context.getString(shown, ContactNames.shown(name)),
            tone,
        )
        Speaker.say(if (name == null) context.getString(spoken) else context.getString(spoken, name))
        later.postDelayed({ showClock() }, ANSWER_LINGER_MS)
    }

    private fun showStatus(text: String, tone: Tone) {
        content?.setBackgroundColor(tone.background)
        statusView?.setTextColor(tone.text)
        statusView?.text = text
        statusView?.visibility = View.VISIBLE
        clockView?.visibility = View.GONE
        callerView?.visibility = View.GONE
    }

    private fun showClock() {
        if (fallSeconds != null) return
        // A call outlasts everything but a fall.
        content?.let { if (wantsCallDomes()) { showCallStatus(it.context); return } }
        // A reminder outlasts every answer: the clock only comes back once she has answered it.
        alertText?.let { showStatus(it, Tone.ALERT); return }
        content?.setBackgroundColor(Tone.CALM.background)
        statusView?.visibility = View.GONE
        clockView?.visibility = View.VISIBLE
        callerView?.visibility = View.VISIBLE
    }

    // ---- window plumbing ------------------------------------------------------------------

    private fun contentParams() = baseParams().apply {
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WINDOW_H
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = 0
    }

    private fun domeParams(centreY: Int) = baseParams().apply {
        width = DOME_W
        height = DOME_MASK_H
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        x = 0
        y = centreY - DOME_MASK_H / 2
    }

    private fun baseParams() = WindowManager.LayoutParams().apply {
        type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        // Not focusable, so emporia's activity underneath keeps key focus and its own domes.
        // Not touch-modal, so a touch outside our bounds reaches it untouched.
        //
        // Shown when locked, because otherwise the window policy drops every overlay the moment
        // the keyguard appears -- which is every time the screen wakes with the cover shut.
        // Measured on the handset: plugging in the charger woke the screen, the keyguard came up,
        // emporia's cover activity was allowed over it and ours were not, so all three of our
        // windows went mPolicyVisibility=false while still added, and emporia's pale clock and its
        // torch and camera came back. The flag is deprecated for activities, which have
        // setShowWhenLocked instead, but an overlay window has no such method and still carries it.
        @Suppress("DEPRECATION")
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
        format = PixelFormat.OPAQUE
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildDome(
        context: Context,
        kind: CoverDomeGlyph.Kind,
        apertureHeight: Int,
        onPress: () -> Unit,
    ): View {
        return CoverDomeGlyph(context, kind, apertureHeight, DOME_DROP).apply {
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onPress()
                true
            }
        }
    }

    // ---- the last call --------------------------------------------------------------------

    /**
     * Missed calls from the last day, newest first, named rather than numbered.
     *
     * Narrowed to [CallLog.Calls.MISSED_TYPE] in the query itself rather than filtered afterwards,
     * because the bug this replaces was exactly a direction nobody checked: taking the newest row
     * and assuming it was incoming announced her own outgoing calls back to her as received ones.
     *
     * The window is a day. Beyond that the sons have long since followed up, and a week-old missed
     * call repeated at every press of the dome is noise she cannot turn off.
     *
     * The call log's cached name is often empty on a phone whose address book she never edits, so
     * fall back to the caregiver's own contact list, which is the one that has the family in it.
     */
    @SuppressLint("Range")
    suspend fun loadMissedCalls(context: Context): Missed? {
        return try {
            val since = System.currentTimeMillis() - MISSED_WINDOW_MS
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.DATE),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.DATE} >= ?",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString(), since.toString()),
                "${CallLog.Calls.DATE} DESC"
            )?.use { c ->
                if (!c.moveToFirst()) return null
                val cached = c.getString(0)
                val number = c.getString(1) ?: ""
                val who = cached?.takeIf { it.isNotBlank() } ?: ContactNames.forNumber(number) ?: number
                Missed(count = c.count, who = who, whenMillis = c.getLong(2))
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not read the call log: ${e.javaClass.simpleName}")
            null
        }
    }

}
