package com.seniorenlauncher.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * One shot of listening, in Spanish, on this phone and nowhere else.
 *
 * On-device recognition is used deliberately rather than as an optimisation. There is no Google
 * account on this handset and there is not going to be one, the owner's rule is that her data stays
 * on his premises, and the cover screen has to answer the same in a dead spot as it does at home.
 * Android System Intelligence provides `RecognitionService` on this device and runs offline.
 *
 * Deliberately one shot, not a wake word. She presses the microphone dome, it listens once, and
 * then it stops: a phone that is always listening is both a battery cost and a thing the family
 * would have to be told about, and she asked for neither.
 */
object VoiceListener {

    private const val TAG = "VoiceListener"

    /** What the listener is doing, for the cover screen to show and say. */
    sealed interface Event {
        /** The microphone is open. Nothing has been heard yet. */
        data object Listening : Event

        /** She finished speaking and this is the best transcript. */
        data class Heard(val transcript: String) : Event

        /** Nothing usable. [heardNothing] separates silence from a failure worth reporting. */
        data class Failed(val code: Int, val heardNothing: Boolean) : Event
    }

    private const val LANGUAGE = "es-ES"

    /** The tail the engine has not committed to yet. Public name, no constant to import. */
    private const val UNSTABLE_TEXT = "android.speech.extra.UNSTABLE_TEXT"

    private var recognizer: SpeechRecognizer? = null
    private var listener: ((Event) -> Unit)? = null

    /** Loudest level this shot heard, so a silent microphone can be told from an unheard word. */
    private var peakRms = -100f

    /**
     * The best thing heard while she was still speaking.
     *
     * This is not a nicety, it is where the transcript actually comes from on this handset. The
     * on-device engine hands its words over as partial results and then, measured here, closes the
     * shot with an empty final result and reports no match: it is discarding a hypothesis it is not
     * sure enough of. Her phone would rather act on the words it did hear than tell an older person
     * woman with severe low vision to say it again.
     */
    private var lastPartial = ""


    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun isAvailable(context: Context): Boolean =
        hasPermission(context) &&
            (SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ||
                SpeechRecognizer.isRecognitionAvailable(context))

    /**
     * Start listening. Must be called on the main thread, which is where [SpeechRecognizer] insists
     * on living and where the cover overlay already runs.
     */
    fun start(context: Context, onEvent: (Event) -> Unit) {
        val app = context.applicationContext
        if (!hasPermission(app)) {
            Log.w(TAG, "RECORD_AUDIO not granted")
            onEvent(Event.Failed(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, false))
            return
        }
        listener = onEvent
        val engine = recognizer ?: create(app) ?: run {
            onEvent(Event.Failed(SpeechRecognizer.ERROR_CLIENT, false))
            return
        }
        peakRms = -100f
        lastPartial = ""
        runCatching { engine.startListening(recognitionIntent()) }
            .onFailure {
                Log.e(TAG, "startListening failed", it)
                onEvent(Event.Failed(SpeechRecognizer.ERROR_CLIENT, false))
            }
    }

    fun cancel() {
        listener = null
        runCatching { recognizer?.cancel() }
    }

    /** Let the engine go when the cover opens; nothing is listening then. */
    fun release() {
        listener = null
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun create(app: Context): SpeechRecognizer? = runCatching {
        val engine = if (SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) {
            Log.i(TAG, "using the on-device recogniser")
            SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
        } else {
            // Kept as a fallback rather than removed: a phone that answers her is worth more than
            // a purity rule, and EXTRA_PREFER_OFFLINE still asks this one to stay local.
            Log.w(TAG, "no on-device recogniser; falling back to the default service")
            SpeechRecognizer.createSpeechRecognizer(app)
        }
        engine.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = emit(Event.Listening)

            override fun onBeginningOfSpeech() {
                Log.i(TAG, "speech began")
            }

            override fun onEndOfSpeech() {
                Log.i(TAG, "speech ended, peak level %.1f dB".format(peakRms))
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (rmsdB > peakRms) peakRms = rmsdB
            }

            override fun onResults(results: Bundle?) {
                val best = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                Log.i(TAG, "heard: ${best ?: "(nothing)"} (peak %.1f dB)".format(peakRms))
                describe("results", results)
                val heard = best ?: lastPartial.ifBlank { null }
                if (heard == null) emit(Event.Failed(SpeechRecognizer.ERROR_NO_MATCH, true))
                else emit(Event.Heard(heard))
            }

            override fun onError(error: Int) {
                Log.w(TAG, "recogniser error $error (peak %.1f dB)".format(peakRms))
                val silence = error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (silence && lastPartial.isNotBlank()) {
                    Log.i(TAG, "no final result; going with what was heard: $lastPartial")
                    emit(Event.Heard(lastPartial))
                    return
                }
                if (error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                ) {
                    // The Spanish pack is not on the phone yet. Ask for it so the next press works;
                    // this is a provisioning accident, not something she can fix.
                    recognizer?.let { download(it) }
                }
                emit(Event.Failed(error, silence))
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                describe("partial", partialResults)
                val stable = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                    .orEmpty()
                val tail = partialResults?.getString(UNSTABLE_TEXT).orEmpty()
                val whole = (stable.trim() + " " + tail.trim()).trim()
                if (whole.isNotBlank()) lastPartial = whole
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        reportSupport(app, engine)
        engine
    }.onFailure { Log.e(TAG, "could not create a recogniser", it) }
        .getOrNull()
        ?.also { recognizer = it }

    private fun emit(event: Event) {
        listener?.invoke(event)
        if (event !is Event.Listening) listener = null
    }

    /**
     * The silence lengths are the whole reason this is built by hand rather than taken from the
     * defaults: she speaks slowly and pauses in the middle of a sentence, and a recogniser tuned
     * for dictation cuts her off after "llama a" and reports no match.
     */
    private fun recognitionIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGE)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, LANGUAGE)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        // Named explicitly because Google's recognition services decide what to hand back partly
        // from who asked, and an unidentified caller is the kind of thing they answer with nothing.
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, "com.seniorenlauncher")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 2000)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2200)
    }

    /**
     * Ask the engine, once, which languages it actually has on the phone, and fetch Spanish if it
     * is missing.
     *
     * This exists because the failure it diagnoses is silent: handed a locale whose model has never
     * been downloaded, the on-device recogniser does not report an unavailable language, it opens
     * the microphone, listens, and returns an empty transcript. From the cover screen that is
     * indistinguishable from her not having spoken.
     */
    private fun reportSupport(app: Context, engine: SpeechRecognizer) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        runCatching {
            engine.checkRecognitionSupport(
                recognitionIntent(),
                app.mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) {
                        Log.i(
                            TAG,
                            "installed=${support.installedOnDeviceLanguages} " +
                                "pending=${support.pendingOnDeviceLanguages} " +
                                "supported=${support.supportedOnDeviceLanguages} " +
                                "online=${support.onlineLanguages}"
                        )
                        val installed = support.installedOnDeviceLanguages.any {
                            it.startsWith("es", ignoreCase = true)
                        }
                        if (!installed) download(engine)
                    }

                    override fun onError(error: Int) {
                        Log.w(TAG, "checkRecognitionSupport error $error")
                        download(engine)
                    }
                }
            )
        }.onFailure { Log.w(TAG, "could not check recognition support", it) }
    }

    private fun download(engine: SpeechRecognizer) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        Log.i(TAG, "asking for the Spanish model")
        runCatching {
            engine.triggerModelDownload(
                recognitionIntent(),
                { it.run() },
                object : ModelDownloadListener {
                    override fun onProgress(completedPercent: Int) {
                        Log.i(TAG, "model download $completedPercent%")
                    }

                    override fun onSuccess() {
                        Log.i(TAG, "model downloaded")
                    }

                    override fun onScheduled() {
                        Log.i(TAG, "model download scheduled")
                    }

                    override fun onError(error: Int) {
                        Log.w(TAG, "model download error $error")
                    }
                }
            )
        }.onFailure { Log.w(TAG, "could not ask for the model", it) }
    }

    /**
     * Write down everything a result bundle holds.
     *
     * Kept because the interesting failure is a bundle that arrives with no transcript in it, and
     * there is no way to tell from outside whether the engine returned an empty list, a list of
     * empty strings, or its answer under some other key.
     */
    private fun describe(what: String, bundle: Bundle?) {
        if (bundle == null) {
            Log.i(TAG, "$what: no bundle")
            return
        }
        val keys = bundle.keySet().joinToString(", ")
        val said = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        Log.i(TAG, "$what: keys [$keys] transcripts ${said?.map { "<" + it + ">" }}")
    }
}
