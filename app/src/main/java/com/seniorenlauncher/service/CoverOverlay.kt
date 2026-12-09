package com.seniorenlauncher.service

import android.annotation.SuppressLint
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
 */
object CoverOverlay {

    private const val TAG = "CoverOverlay"

    /** The cut-out shows the top 547 px of a 720x1440 panel. Measured on the handset. */
    private const val WINDOW_H = 547

    private const val TOP_DOME_CY = 824
    private const val BOTTOM_DOME_CY = 1014
    private const val DOME_W = 220

    /**
     * Each dome window has to cover emporia's own glyph completely, or its torch bulb peeps out
     * around ours. Measured on the handset: the bulb spans y 780..867 and the camera y 986..1041,
     * while the answer and reject handsets live between y 876 and y 961. These heights sit inside
     * that gap, so nothing of ours is ever drawn over the two icons she needs to see while it
     * rings.
     */
    private const val TOP_DOME_H = 96      // aperture y 776..872, window y 776..882
    private const val BOTTOM_DOME_H = 84   // aperture y 972..1056, window y 972..1066

    /**
     * How far below the dome centre the glyph is drawn. The centres were taken from emporia's own
     * hit targets, but seen through the moulded plastic the glyphs sat high in the aperture; the
     * owner asked for about ten pixels.
     *
     * The window grows downwards by this much rather than moving: dropping the whole window left
     * the top six pixels of emporia's bulb showing above ours, measured on the handset. So the top
     * edge stays where it covers emporia's glyph and only what we paint moves.
     */
    private const val DOME_DROP = 10

    private var content: View? = null
    private var topDome: View? = null
    private var bottomDome: View? = null
    private var clockView: TextView? = null
    private var callerView: TextView? = null
    private var statusView: TextView? = null
    private var tickReceiver: BroadcastReceiver? = null
    private var lastCall: LastCall? = null
    private var contacts: List<QuickContact> = emptyList()
    private var voiceBusy = false
    private val main = Handler(Looper.getMainLooper())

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
    }

    val isShowing: Boolean get() = content != null

    data class LastCall(val who: String, val whenMillis: Long, val missed: Boolean)

    fun show(context: Context) {
        if (isShowing) return
        val app = context.applicationContext
        val wm = app.getSystemService(WindowManager::class.java) ?: return

        try {
            content = buildContent(app).also { wm.addView(it, contentParams()) }
            topDome = buildDome(app, CoverDomeGlyph.Kind.SPEAKER, TOP_DOME_H) { onTopDome(app) }
                .also { wm.addView(it, domeParams(TOP_DOME_CY, TOP_DOME_H)) }
            bottomDome = buildDome(app, CoverDomeGlyph.Kind.MICROPHONE, BOTTOM_DOME_H) { onBottomDome(app) }
                .also { wm.addView(it, domeParams(BOTTOM_DOME_CY, BOTTOM_DOME_H)) }
        } catch (e: Exception) {
            // A refused overlay must not take the launcher down with it; emporia's cover screen
            // is still there underneath, so she is never left with a blank cover.
            Log.e(TAG, "could not show the cover overlay", e)
            hide(app)
            return
        }

        refresh(app)
        tickReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) = refresh(app)
        }.also { app.registerReceiver(it, IntentFilter(Intent.ACTION_TIME_TICK)) }
    }

    fun hide(context: Context) {
        val app = context.applicationContext
        val wm = app.getSystemService(WindowManager::class.java)
        tickReceiver?.let { runCatching { app.unregisterReceiver(it) } }
        tickReceiver = null
        main.removeCallbacksAndMessages(null)
        VoiceListener.release()
        voiceBusy = false
        for (view in listOfNotNull(content, topDome, bottomDome)) {
            runCatching { wm?.removeView(view) }
        }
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
        val call = lastCall
        callerView?.text = when {
            call == null -> ""
            call.missed -> context.getString(R.string.cover_missed_from, call.who)
            else -> call.who
        }
        callerView?.setTextColor(if (call?.missed == true) Color.parseColor("#FF6B6B") else Color.WHITE)
    }

    /** Called from a background thread; the views are updated on the next tick or show. */
    fun setLastCall(call: LastCall?) {
        lastCall = call
    }

    /**
     * Her contact list, read on the same background pass as the last call. Held here because a
     * voice command has to be answered in the moment: going to the database after she has already
     * spoken adds a wait to the one interaction that must feel immediate.
     */
    fun setContacts(list: List<QuickContact>) {
        contacts = list
    }

    // ---- the two domes we take ------------------------------------------------------------

    private fun onTopDome(context: Context) {
        val spoken = StringBuilder(context.getString(R.string.cover_spoken_time, clockView?.text ?: ""))
        lastCall?.let { call ->
            spoken.append(" ")
            spoken.append(
                context.getString(
                    if (call.missed) R.string.cover_spoken_missed else R.string.cover_spoken_called,
                    call.who
                )
            )
        }
        Speaker.say(spoken.toString())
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
        showStatus(context.getString(R.string.cover_voice_prompt), Tone.LISTENING)
        // Said first and listened for afterwards, never both at once: at the accessibility volume
        // this speaks at, the microphone hears the phone saying "dime" and nothing else.
        var started = false
        val begin = {
            if (!started && voiceBusy) {
                started = true
                beginListening(context)
            }
        }
        Speaker.say(context.getString(R.string.cover_voice_prompt_spoken), onDone = begin)
        main.postDelayed(begin, PROMPT_FALLBACK_MS)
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
                main.postDelayed({ showClock() }, ANSWER_LINGER_MS)
            }

            is VoiceCommand.Call -> {
                val who = command.contact.name
                showStatus(context.getString(R.string.cover_voice_calling, who), Tone.WORKING)
                // Said before dialling, not after: the call screen takes the cover over, and this
                // sentence is her only confirmation that it understood the right name.
                Speaker.say(context.getString(R.string.cover_voice_calling_spoken, who)) {
                    voiceBusy = false
                    placeCall(context, command.contact.phoneNumber)
                }
                main.postDelayed({
                    if (voiceBusy) {
                        voiceBusy = false
                        placeCall(context, command.contact.phoneNumber)
                    }
                }, PROMPT_FALLBACK_MS)
            }

            is VoiceCommand.Ambiguous -> answer(
                context,
                R.string.cover_voice_which_one,
                R.string.cover_voice_which_one_spoken,
                Tone.LISTENING,
                command.contacts.joinToString(", ") { it.name }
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
        VoiceListener.cancel()
        Speaker.stop()
        main.removeCallbacksAndMessages(null)
        (bottomDome as? CoverDomeGlyph)?.active = false
        voiceBusy = false
        showClock()
    }

    /**
     * Say it and show it, then give her the clock back.
     *
     * The shown and the spoken wording are separate resources on purpose. What is shown is upper
     * case and unaccented so it can be read through the cover window; read aloud, that same string
     * comes out wrong, because a Spanish engine handed OIDO with no accent stresses the diphthong
     * and says something that is not the word. Everything spoken goes through its own sentence.
     */
    private fun answer(context: Context, shown: Int, spoken: Int, tone: Tone, vararg args: Any) {
        voiceBusy = false
        showStatus(context.getString(shown, *args), tone)
        Speaker.say(context.getString(spoken, *args))
        main.postDelayed({ showClock() }, ANSWER_LINGER_MS)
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

    private fun domeParams(centreY: Int, domeHeight: Int) = baseParams().apply {
        width = DOME_W
        height = domeHeight + DOME_DROP
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        x = 0
        y = centreY - domeHeight / 2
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
     * The most recent call, named rather than numbered. The call log's cached name is often empty
     * on a phone whose address book she never edits, so fall back to the caregiver's own contact
     * list, which is the one that actually has the family in it.
     */
    @SuppressLint("Range")
    suspend fun loadLastCall(context: Context): LastCall? {
        return try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE),
                null, null, "${CallLog.Calls.DATE} DESC LIMIT 1"
            )?.use { c ->
                if (!c.moveToFirst()) return null
                val cached = c.getString(0)
                val number = c.getString(1) ?: ""
                val type = c.getInt(2)
                val date = c.getLong(3)
                val who = cached?.takeIf { it.isNotBlank() } ?: ContactNames.forNumber(number) ?: number
                LastCall(who, date, type == CallLog.Calls.MISSED_TYPE)
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not read the call log: ${e.javaClass.simpleName}")
            null
        }
    }

}
