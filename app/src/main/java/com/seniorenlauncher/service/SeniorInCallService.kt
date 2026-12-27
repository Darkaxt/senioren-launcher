package com.seniorenlauncher.service

import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.util.Log
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.MainActivity
import com.seniorenlauncher.util.PhoneNumbers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
        
        /** True from the moment telecom has a call, also while its caller is still being checked. */
        @Volatile
        var isBusy = false
            private set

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

    /** Every call the phone has, filtered or not. Main thread only, like all of telecom's callbacks. */
    private val live = LinkedHashSet<Call>()

    /** The ones that passed the filters and are hers to see, with the name to say. */
    private val shown = LinkedHashMap<Call, String?>()

    /** The call the phone is ringing for. */
    private var ringing: Call? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call?, state: Int) {
            Log.d(TAG, "Call state changed: $state")
            if (state == Call.STATE_ACTIVE && forceSpeakerOnNextCall) {
                Log.d(TAG, "Call active, forcing speaker route")
                setAudioRoute(CallAudioState.ROUTE_SPEAKER)
                forceSpeakerOnNextCall = false
            }
            ringIfNeeded()
            if (call == null || call !in shown) return
            // Whichever call she is talking on has the screen; what the other one does is not shown.
            if (state == Call.STATE_ACTIVE) _currentCall.value = call
            if (call === _currentCall.value) _callState.value = state
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        instance = this
        live += call
        callsChanged()
        call.registerCallback(callCallback)

        // Both filters are for people ringing her. A call she makes herself always gets its call
        // screen, whoever it is to; without one there is nothing to hang up with.
        if (!isIncoming(call)) {
            show(call, null)
            return
        }
        val number = call.details.handle?.schemeSpecificPart
        scope.launch {
            val caller = withContext(Dispatchers.IO) {
                // A filter that cannot be read must not cost her the call.
                runCatching { screen(number) }.getOrElse {
                    Log.w(TAG, "could not check the caller: ${it.javaClass.simpleName}")
                    Caller(blocked = false, name = null)
                }
            }
            // The caller may have given up meanwhile. Showing a call that is gone would leave the
            // phone believing it is busy.
            if (call !in live || call.state == Call.STATE_DISCONNECTED || call.state == Call.STATE_DISCONNECTING) {
                return@launch
            }
            if (caller.blocked) {
                Log.i(TAG, "Blocking a filtered call")
                call.reject(false, null)
                return@launch
            }
            show(call, caller.name)
        }
    }

    private class Caller(val blocked: Boolean, val name: String?)

    /** Known and blocked are whole numbers; a withheld one is unknown to every list. */
    private suspend fun screen(number: String?): Caller {
        val db = LauncherApp.instance.database
        val contacts = db.contactDao().getAllSync()
        val contact = contacts.firstOrNull { PhoneNumbers.same(it.phoneNumber, number) }
        val strangersOut = LauncherApp.instance.settingsRepository.settingsFlow.first().scamProtectionEnabled
        val blocked = (strangersOut && contact == null) ||
            db.blockedDao().getAllSync().any { PhoneNumbers.same(it.phoneNumber, number) }
        return Caller(blocked, contact?.name)
    }

    private fun isIncoming(call: Call): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            call.details.callDirection == Call.Details.DIRECTION_INCOMING
        } else {
            // Only a call somebody else makes is already ringing when it is added.
            call.state == Call.STATE_RINGING
        }

    private fun show(call: Call, callerName: String?) {
        shown[call] = callerName
        _audioState.value = callAudioState
        _currentCall.value = call
        _callState.value = call.state

        ringIfNeeded()

        // With the cover shut, emporia's cover screen is in front and its green and red
        // domes are what she presses to answer. Bringing our own call UI up would push it
        // behind us and leave those domes pressing nothing. So we stay out of the way and
        // only speak; answering remains emporia's, which is the one thing that must never
        // fail.
        if (CoverState.closed.value) {
            Log.i(TAG, "cover shut: leaving the call screen to emporia")
            return
        }

        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("NAVIGATE_TO", "incoming_call")
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start call UI", e)
        }
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        Log.d(TAG, "Call removed")
        call.unregisterCallback(callCallback)
        live -= call
        shown -= call
        if (_currentCall.value === call) {
            val next = shown.keys.lastOrNull()
            _currentCall.value = next
            _callState.value = next?.state ?: Call.STATE_DISCONNECTED
        }
        callsChanged()
    }

    /**
     * Ring for a call she may answer, whatever screen is in front, and say who it is. Not during
     * another call: telecom plays its own call waiting tone there, and a voice on top would cost
     * her what she is listening to. When that call ends, the waiting one starts from its first ring.
     */
    private fun ringIfNeeded() {
        val talking = live.any { it.state == Call.STATE_ACTIVE || it.state == Call.STATE_DIALING }
        val next = if (talking) null else shown.keys.lastOrNull { it.state == Call.STATE_RINGING }
        if (next === ringing) return
        ringing = next
        if (next == null) {
            CallRinger.stop()
        } else {
            CallRinger.start(this)
            CallAnnouncer.announce(this, shown[next]) { ringing === next }
        }
    }

    private fun callsChanged() {
        ringIfNeeded()
        isBusy = live.isNotEmpty()
        CoverOverlay.phoneCallsChanged(this)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        _audioState.value = audioState
    }

    override fun onDestroy() {
        scope.cancel()
        live.clear()
        shown.clear()
        _currentCall.value = null
        _callState.value = Call.STATE_DISCONNECTED
        callsChanged()
        if (instance === this) instance = null
        super.onDestroy()
    }
}
