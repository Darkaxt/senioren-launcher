package com.seniorenlauncher.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * One shared Spanish voice for the whole app.
 *
 * She has severe low vision and also hears poorly, so neither speech nor large type is
 * sufficient on its own: everything important is said and shown, and each has to carry on its own.
 * That shapes the voice here -- slower than default, routed to the loudspeaker, and spoken over a
 * briefly ducked ringtone rather than underneath it. Every screen that used to build its own
 * TextToSpeech instance can use this one, so we never hold two engines open at once.
 */
object Speaker {

    private const val TAG = "Speaker"

    /**
     * How much louder than the engine speaks, in hundredths of a decibel. Every volume on the phone
     * is already at its end, and the voice still has room: the enhancer lifts the quiet parts and
     * holds back the peaks instead of clipping them.
     */
    private const val BOOST_MB = 900

    private var tts: TextToSpeech? = null
    private var ready = false

    /** True once a voice is chosen that never sends what it says to a server. */
    @Volatile
    var isPrivate = false
        private set
    private var appContext: Context? = null
    private var focusRequest: AudioFocusRequest? = null

    /** The audio session every sentence is played in, and the effect that sits on it. */
    private var session = AudioManager.ERROR
    private var booster: LoudnessEnhancer? = null
    private val pending = ArrayDeque<Utterance>()
    private val main = Handler(Looper.getMainLooper())

    /** One thing to say, and whoever is waiting for it to finish. */
    private data class Utterance(
        val text: String,
        val interrupt: Boolean,
        val onDone: (() -> Unit)?,
    )

    /** Whoever is waiting for a sentence to end, by its id. Emptied when the sentences are dropped. */
    private val waiting = ConcurrentHashMap<String, () -> Unit>()

    /** The last sentence handed to the engine; the audio focus is given back when it ends. */
    @Volatile
    private var lastId: String? = null
    private val ids = AtomicLong()

    /** True once the engine speaks at once, instead of keeping the sentence for later. */
    val isReady: Boolean get() = ready

    fun init(context: Context) {
        if (tts != null) return
        val app = context.applicationContext
        appContext = app
        tts = TextToSpeech(app) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (!ready) {
                Log.w(TAG, "TextToSpeech unavailable: status $status")
                pending.clear()
                return@TextToSpeech
            }
            tts?.language = Locale("es", "ES")
            // Clearly slower than default. She follows a slow sentence; a normal-rate one she
            // asks to have repeated.
            tts?.setSpeechRate(0.82f)
            // Spoken as an accessibility cue rather than media, so it is not ducked away by a
            // ringtone and does not pause whatever else is playing.
            tts?.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .build()
            )
            selectClearestSpanishVoice()
            boost(app)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = finished(utteranceId)
                @Deprecated("Replaced by onError(String, int)", ReplaceWith(""))
                override fun onError(utteranceId: String?) = finished(utteranceId)
                override fun onError(utteranceId: String?, errorCode: Int) = finished(utteranceId)
            })
            while (pending.isNotEmpty()) {
                val next = pending.removeFirst()
                speakNow(next)
            }
        }
    }

    /**
     * @param interrupt true drops anything still being spoken. Use it for a new announcement that
     *   replaces the old one; leave it false to queue behind one already in progress.
     */
    fun say(text: String, interrupt: Boolean = true, onDone: (() -> Unit)? = null) {
        if (text.isBlank()) return
        // That it spoke, not what it said: the sentence can name whoever is calling her.
        Log.i(TAG, "saying ${text.length} characters")
        val utterance = Utterance(text, interrupt, onDone)
        if (!ready) {
            // Spoken as soon as the engine reports in. Only the most recent few matter.
            if (pending.size > 4) pending.removeFirst()
            pending.addLast(utterance)
            return
        }
        speakNow(utterance)
    }

    private fun speakNow(utterance: Utterance) {
        prepareAudio()
        // An interrupting utterance drops whatever was being spoken, so whoever was waiting on that
        // one is waiting on something that will never finish. Forget it rather than fire it late.
        if (utterance.interrupt) waiting.clear()
        val id = "speaker-${ids.incrementAndGet()}"
        lastId = id
        utterance.onDone?.let { waiting[id] = it }
        val mode = if (utterance.interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val params = Bundle().apply {
            if (booster != null) putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, session)
        }
        if (tts?.speak(utterance.text, mode, params, id) != TextToSpeech.SUCCESS) {
            Log.w(TAG, "the voice did not take the sentence")
            finished(id)
        }
    }

    /** Without the effect she still hears the voice, only as loud as the engine makes it. */
    private fun boost(context: Context) {
        booster?.release()
        booster = null
        try {
            session = context.getSystemService(AudioManager::class.java).generateAudioSessionId()
            if (session == AudioManager.ERROR) return
            val effect = LoudnessEnhancer(session)
            val on = runCatching {
                effect.setTargetGain(BOOST_MB)
                effect.setEnabled(true) == AudioEffect.SUCCESS && effect.enabled
            }.getOrDefault(false)
            if (on) booster = effect else effect.release()
            Log.i(TAG, if (on) "voice set ${BOOST_MB / 100} dB louder" else "the voice stays as loud as the engine makes it")
        } catch (e: RuntimeException) {
            Log.w(TAG, "the voice cannot be made louder: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The engine has stopped speaking this sentence. Reported on a binder thread, so it is dealt
     * with on the main thread: the cover overlay's windows are what is usually waiting on it. A
     * sentence that was replaced may still report late, and then ends nothing but itself.
     */
    private fun finished(id: String?) {
        main.post {
            if (id == lastId) releaseAudio()
            if (id != null) waiting.remove(id)?.invoke()
        }
    }

    /**
     * Engines usually hand out whichever Spanish voice is listed first, which is often the small
     * low-quality one. She is hard of hearing, so clarity is worth choosing deliberately: take the
     * highest-quality Spanish voice that works without a network, and never one flagged as
     * needing one -- the cover screen has to speak the same in a dead spot as at home.
     */
    private fun selectClearestSpanishVoice() {
        val engine = tts ?: return
        val best = try {
            engine.voices
                ?.filter { it.locale.language == "es" && !it.isNetworkConnectionRequired }
                ?.filterNot { it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true }
                // Spain first: she is in Spain and a Latin American voice is a further small
                // obstacle to someone already straining to hear.
                ?.maxWithOrNull(compareBy({ if (it.locale.country == "ES") 1 else 0 }, { it.quality }))
        } catch (e: Exception) {
            Log.w(TAG, "could not enumerate voices: ${e.javaClass.simpleName}")
            null
        }
        if (best == null) {
            Log.w(TAG, "no offline Spanish voice found; using the engine default")
            return
        }
        Log.i(TAG, "voice: ${best.name} (${best.locale}, quality ${best.quality})")
        isPrivate = engine.setVoice(best) == TextToSpeech.SUCCESS
    }

    /**
     * Make the announcement audible to someone hard of hearing: the accessibility stream at full
     * volume, and transient focus so a ringtone or media ducks under it for the sentence rather
     * than burying it. Focus is released when the engine reports the utterance done.
     */
    private fun prepareAudio() {
        val audio = appContext?.getSystemService(AudioManager::class.java) ?: return
        try {
            val stream = AudioManager.STREAM_ACCESSIBILITY
            audio.setStreamVolume(stream, audio.getStreamMaxVolume(stream), 0)
        } catch (e: SecurityException) {
            // Do Not Disturb can forbid a volume change; the announcement still plays.
            Log.w(TAG, "could not raise the accessibility volume: ${e.javaClass.simpleName}")
        }
        if (focusRequest != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .build()
            )
            .build()
        audio.requestAudioFocus(request)
        focusRequest = request
    }

    private fun releaseAudio() {
        val audio = appContext?.getSystemService(AudioManager::class.java) ?: return
        focusRequest?.let { audio.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    /** Silence, also for what was still waiting for the engine to start. */
    fun stop() {
        pending.clear()
        waiting.clear()
        lastId = null
        tts?.stop()
        releaseAudio()
    }

    fun shutdown() {
        tts?.shutdown()
        tts = null
        booster?.release()
        booster = null
        ready = false
        isPrivate = false
        waiting.clear()
        lastId = null
        releaseAudio()
        pending.clear()
    }
}
