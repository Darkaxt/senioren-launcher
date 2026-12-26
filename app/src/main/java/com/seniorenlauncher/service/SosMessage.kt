package com.seniorenlauncher.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.seniorenlauncher.R
import com.seniorenlauncher.data.model.QuickContact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The text that tells her family she needs help, with where she is when that is known.
 *
 * Apart from [SOSService] because it must also go out when Android refuses to start that service.
 */
object SosMessage {
    private const val TAG = "SosMessage"
    private const val LOCATION_WAIT_MS = 5_000L

    suspend fun send(context: Context, contacts: List<QuickContact>) {
        val location = try {
            withTimeoutOrNull(LOCATION_WAIT_MS) { locate(context) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "no location: ${e.javaClass.simpleName}")
            null
        }

        // The recipients are her sons in Spain, so the alert is in Spanish.
        val message = location
            ?.let { context.getString(R.string.sos_sms_with_location, "https://www.google.com/maps?q=${it.latitude},${it.longitude}") }
            ?: context.getString(R.string.sos_sms_no_location)

        val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        contacts.forEach { contact ->
            try {
                smsManager?.sendTextMessage(contact.phoneNumber, null, message, null, null)
            } catch (e: Exception) {
                Log.e(TAG, "an SOS text could not be sent: ${e.javaClass.simpleName}")
            }
        }
    }

    fun hasLocationPermission(context: Context): Boolean =
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    private suspend fun locate(context: Context): Location? {
        if (!hasLocationPermission(context)) return null
        val client = LocationServices.getFusedLocationProviderClient(context)
        return try {
            val last = client.lastLocation.await()
            if (last != null && System.currentTimeMillis() - last.time < 60_000) last
            else client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).await()
        } catch (e: SecurityException) {
            Log.w(TAG, "Android refused the location", e)
            null
        }
    }
}
