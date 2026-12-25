package com.seniorenlauncher.service

import android.content.Intent
import android.media.AudioManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.util.Log
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.MainActivity
import com.seniorenlauncher.R
import com.seniorenlauncher.util.ContactNames
import com.seniorenlauncher.util.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SeniorInCallService : InCallService() {

    companion object {
        private const val TAG = "SeniorInCallService"
        
        private val _currentCall = MutableStateFlow<Call?>(null)
        val currentCall: StateFlow<Call?> = _currentCall
        
        private val _callState = MutableStateFlow<Int>(Call.STATE_CONNECTING)
        val callState: StateFlow<Int> = _callState
        
        private val _audioState = MutableStateFlow<CallAudioState?>(null)
        val audioState: StateFlow<CallAudioState?> = _audioState
        
        private var instance: SeniorInCallService? = null

        private var forceSpeakerOnNextCall = false

        fun setForceSpeaker(enabled: Boolean) {
            forceSpeakerOnNextCall = enabled
            Log.d(TAG, "Force speaker set to: $enabled")
        }

        fun acceptCall() {
            val call = _currentCall.value
            if (call != null && call.state == Call.STATE_RINGING) {
                call.answer(0)
            }
        }

        fun endCall() {
            val call = _currentCall.value
            if (call != null) {
                if (call.state == Call.STATE_RINGING) {
                    call.reject(false, null)
                } else {
                    call.disconnect()
                }
            }
        }
        
        fun toggleSpeaker() {
            val currentAudio = _audioState.value ?: return
            val newRoute = if (currentAudio.route == CallAudioState.ROUTE_SPEAKER) {
                CallAudioState.ROUTE_WIRED_OR_EARPIECE
            } else {
                CallAudioState.ROUTE_SPEAKER
            }
            instance?.setAudioRoute(newRoute)
        }
    }

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call?, state: Int) {
            Log.d(TAG, "Call state changed: $state")
            _callState.value = state
            
            if (state == Call.STATE_ACTIVE && forceSpeakerOnNextCall) {
                Log.d(TAG, "Call active, forcing speaker route")
                setAudioRoute(CallAudioState.ROUTE_SPEAKER)
                forceSpeakerOnNextCall = false 
            }

            if (call != null) {
                _currentCall.value = call
            }
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val handle = call.details.handle?.schemeSpecificPart ?: ""
        Log.d(TAG, "Call added from: $handle")

        val scope = CoroutineScope(Dispatchers.IO)
        scope.launch {
            val db = LauncherApp.instance.database
            val settings = LauncherApp.instance.settingsRepository.settingsFlow.first()
            val sosContacts = db.contactDao().getSosContactsSync()
            val isSos = sosContacts.any { it.phoneNumber.contains(handle) }
            val blockedNumbers = db.blockedDao().getAllSync()
            val isBlocked = blockedNumbers.any { it.phoneNumber.contains(handle) }

            // Both filters are for people ringing her. A call she makes herself always gets its call
            // screen, whoever it is to; without one there is nothing to hang up with.
            val incoming = call.details.callDirection == Call.Details.DIRECTION_INCOMING

            // 1. Check Anti-Scam Filter
            if (incoming && settings.scamProtectionEnabled && !isSos) {
                val contacts = db.contactDao().getAllSync()
                val isKnown = contacts.any { it.phoneNumber.contains(handle) }
                if (!isKnown) {
                    Log.i(TAG, "Blocking unknown call (Scam Protection)")
                    call.reject(false, null)
                    return@launch
                }
            }

            // 2. Check Manual Blocklist
            if (incoming && isBlocked) {
                Log.i(TAG, "Blocking blacklisted number: $handle")
                call.reject(false, null)
                return@launch
            }

            // 3. Normal call flow
            val callerName = ContactNames.forNumber(handle)
            withContext(Dispatchers.Main) {
                call.registerCallback(callCallback)
                instance = this@SeniorInCallService
                _audioState.value = callAudioState
                _currentCall.value = call
                _callState.value = call.state

                if (call.state == Call.STATE_RINGING) announceCaller(call, callerName)

                // With the cover shut, emporia's cover screen is in front and its green and red
                // domes are what she presses to answer. Bringing our own call UI up would push it
                // behind us and leave those domes pressing nothing. So we stay out of the way and
                // only speak; answering remains emporia's, which is the one thing that must never
                // fail.
                if (CoverState.closed.value) {
                    Log.i(TAG, "cover shut: leaving the call screen to emporia")
                    return@withContext
                }

                try {
                    val intent = Intent(this@SeniorInCallService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra("NAVIGATE_TO", "incoming_call")
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start call UI", e)
                }
            }
        }
    }

    /**
     * Say who is calling, out loud, while it rings.
     *
     * She sees badly and hears badly, so the name is both spoken and shown; this is the spoken
     * half. The ringtone would otherwise drown it: on this handset the accessibility stream is
     * aliased to music, so audio focus does not duck STREAM_RING at all and the ring volume has
     * to be taken down for the sentence and put back afterwards. It repeats a few times because a
     * single announcement is easy to miss, and stops the moment the call stops ringing.
     */
    private fun announceCaller(call: Call, callerName: String?) {
        val audio = getSystemService(AudioManager::class.java)
        val ringVolume = runCatching { audio.getStreamVolume(AudioManager.STREAM_RING) }.getOrNull()
        val text = callerName
            ?.let { getString(R.string.incall_announce, it) }
            ?: getString(R.string.incall_announce_unknown)

        CoroutineScope(Dispatchers.Main).launch {
            try {
                repeat(4) { round ->
                    if (call.state != Call.STATE_RINGING) return@launch
                    if (ringVolume != null) {
                        runCatching { audio.setStreamVolume(AudioManager.STREAM_RING, 1, 0) }
                    }
                    Speaker.say(text)
                    delay(2800)
                    if (ringVolume != null) {
                        runCatching { audio.setStreamVolume(AudioManager.STREAM_RING, ringVolume, 0) }
                    }
                    if (round < 3) delay(3500)
                }
            } finally {
                // Whatever happens -- answered, rejected, cancelled -- she must not be left with a
                // phone that rings at volume 1 for the rest of the day.
                if (ringVolume != null) {
                    runCatching { audio.setStreamVolume(AudioManager.STREAM_RING, ringVolume, 0) }
                }
                Speaker.stop()
            }
        }
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        Log.d(TAG, "Call removed")
        call.unregisterCallback(callCallback)
        _currentCall.value = null
        _callState.value = Call.STATE_DISCONNECTED
        instance = null
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        _audioState.value = audioState
    }
}
