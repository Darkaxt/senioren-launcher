package com.seniorenlauncher.service

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.telephony.SmsManager
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.seniorenlauncher.LauncherApp
import android.telecom.Call
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.QuickContact
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await

class SOSService : Service() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val tag = "SOSService"

    /** Set when this run must send the SMS and stop there. See [EXTRA_SMS_ONLY]. */
    private var smsOnly = false

    companion object {
        /**
         * Send the message and do not ring anybody.
         *
         * The fall detector sets it. A fall is a guess, and the owner wanted a wrong guess to cost
         * his brother a text message rather than a phone call in the middle of the night. Her own
         * SOS button, which is not a guess, still rings the whole chain.
         */
        const val EXTRA_SMS_ONLY = "sms_only"

        /** How long to wait for the outgoing call to reach the telecom stack at all. */
        private const val CALL_APPEAR_TIMEOUT_MS = 10_000L
        /** How long one contact may ring before the chain moves on to the next one. */
        private const val RING_TIMEOUT_MS = 35_000L
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        smsOnly = intent?.getBooleanExtra(EXTRA_SMS_ONLY, false) == true
        val notification = NotificationCompat.Builder(this, LauncherApp.CH_SOS)
            .setContentTitle(getString(R.string.sos_notification_title))
            .setContentText(getString(R.string.sos_notification_text))
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val specialUse = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (hasLocationPermission()) {
                try {
                    startForeground(1001, notification, specialUse or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                } catch (e: SecurityException) {
                    Log.w(tag, "Android heeft het locatie-servicetype geweigerd", e)
                    startForeground(1001, notification, specialUse)
                }
            } else {
                startForeground(1001, notification, specialUse)
            }
        } else {
            startForeground(1001, notification)
        }

        scope.launch {
            try {
                processSOS()
            } catch (e: Exception) {
                Log.e(tag, "Fout bij uitvoeren SOS", e)
            } finally {
                // We stoppen de service niet direct, zodat de intercom-modus actief kan blijven
                delay(10000)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    private suspend fun processSOS() {
        val context = applicationContext
        val dao = LauncherApp.instance.database.contactDao()
        val sosContacts = dao.getSosContacts().first()

        if (sosContacts.isEmpty()) {
            Log.w(tag, "Geen SOS contacten gevonden")
            return
        }

        // 1. Locatie ophalen
        val location = try {
            withTimeoutOrNull(5_000) { getLocation() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(tag, "Fout bij ophalen locatie", e)
            null
        }

        val mapsUrl = location?.let { "https://www.google.com/maps?q=${it.latitude},${it.longitude}" }
        // The recipients are her sons in Spain, so the alert is in Spanish.
        val message = if (mapsUrl != null) {
            getString(R.string.sos_sms_with_location, mapsUrl)
        } else {
            getString(R.string.sos_sms_no_location)
        }

        // 2. SMS versturen naar alle SOS contacten
        val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        
        sosContacts.forEach { contact ->
            try {
                smsManager?.sendTextMessage(contact.phoneNumber, null, message, null, null)
            } catch (e: Exception) {
                Log.e(tag, "SOS-sms kon niet worden verzonden: ${e.javaClass.simpleName}")
            }
        }

        if (smsOnly) {
            Log.i(tag, "SOS sent by SMS only; not ringing anybody")
            return
        }

        // 3. Speaker first, so whoever picks up is audible wherever the phone is lying.
        SeniorInCallService.setForceSpeaker(true)

        // 4. Call the emergency contacts in their saved order until one of them actually answers.
        // Upstream only ever dialled the first one and gave up if nobody picked up.
        for (contact in sosContacts) {
            makeEmergencyCall(contact.phoneNumber)
            if (awaitAnswered()) {
                Log.i(tag, "SOS call answered")
                return
            }
            // Nobody answered: hang up what is left before trying the next number, or the new
            // call would queue behind a ringing one.
            SeniorInCallService.endCall()
            delay(2_000)
        }
        Log.w(tag, "No emergency contact answered")
    }

    /**
     * True as soon as the outgoing call becomes active, false if it is rejected, hangs up, or rings
     * unanswered for [RING_TIMEOUT_MS]. The call object is polled rather than the retained state
     * flow, whose value still describes the previous call when a new one is placed.
     */
    private suspend fun awaitAnswered(): Boolean {
        val call = withTimeoutOrNull(CALL_APPEAR_TIMEOUT_MS) {
            SeniorInCallService.currentCall.first { it != null }
        } ?: return false

        return withTimeoutOrNull(RING_TIMEOUT_MS) {
            var answered = false
            while (isActive) {
                val state = call.state
                if (state == Call.STATE_ACTIVE) {
                    answered = true
                    break
                }
                if (state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING) break
                delay(500)
            }
            answered
        } ?: false
    }

    private fun makeEmergencyCall(phoneNumber: String) {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            val intent = Intent(Intent.ACTION_CALL).apply {
                data = Uri.parse("tel:$phoneNumber")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }
    }

    private fun hasLocationPermission(): Boolean =
        ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private suspend fun getLocation(): Location? {
        if (!hasLocationPermission()) return null

        val fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        return try {
            val lastLocation = fusedLocationClient.lastLocation.await()
            if (lastLocation != null && (System.currentTimeMillis() - lastLocation.time) < 60_000) {
                lastLocation
            } else {
                fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).await()
            }
        } catch (e: SecurityException) {
            Log.w(tag, "Android heeft het ophalen van locatie geweigerd", e)
            null
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
