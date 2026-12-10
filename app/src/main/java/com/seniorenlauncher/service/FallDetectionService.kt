package com.seniorenlauncher.service
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.*
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.BuildConfig
import com.seniorenlauncher.R
import com.seniorenlauncher.util.PermissionUtils
import kotlinx.coroutines.*
import kotlin.math.sqrt

class FallDetectionService : Service(), SensorEventListener {
    companion object {
        private const val TAG = "FallDetectionService"

        /**
         * Debug builds only: pretend the phone has just landed on the floor.
         *
         * There is no way to feed the accelerometer a fall over adb, so without this the alarm,
         * the countdown on the cover and the dome cancel could only be tried by throwing her
         * phone across the room.
         */
        const val EXTRA_SIMULATE_FALL = "simulate_fall"

        /** How long the phone must lie still after the impact before this is a fall. */
        private const val STILL_MS = 3_000L

        /** How far from plain gravity still counts as lying still, in m/s squared. */
        private const val STILL_TOLERANCE = 2.5f
    }

    private lateinit var sensorMgr: SensorManager
    private var freeFall = false

    /** When the impact landed, while we wait to see whether anything moves afterwards. */
    private var impactAt: Long? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); sensorMgr = getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasRequiredPermissions()) {
            Log.e(TAG, "Missing permissions for FallDetectionService. Stopping service.")
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = NotificationCompat.Builder(this, LauncherApp.CH_GENERAL)
            .setContentTitle(getString(R.string.service_fall_detection_active))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
            
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1002, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
        } else {
            startForeground(1002, notification)
        }
            
        sensorMgr.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensorMgr.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }

        if (BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_SIMULATE_FALL, false) == true) {
            Log.i(TAG, "simulated fall requested")
            onFall()
        }
        return START_STICKY
    }
    /**
     * Free fall, then an impact, then stillness.
     *
     * The first two alone are a phone dropped on a table, and a phone is dropped on a table most
     * days. What separates that from her lying on the kitchen floor is what happens next: a
     * dropped phone gets picked up within a second or two, and she does not get up. So after the
     * impact the accelerometer has to read close to rest, with nothing moving it, for
     * [STILL_MS] before this calls it a fall.
     *
     * It is the cheapest thing that removes most false alarms, and false alarms are what would
     * make her sons stop reading the messages.
     */
    override fun onSensorChanged(event: SensorEvent?) {
        event ?: return
        val a = sqrt(event.values[0]*event.values[0]+event.values[1]*event.values[1]+event.values[2]*event.values[2])
        val now = System.currentTimeMillis()

        impactAt?.let { impact ->
            // Anything that is not the phone lying where it landed calls the whole thing off.
            if (kotlin.math.abs(a - SensorManager.GRAVITY_EARTH) > STILL_TOLERANCE) {
                impactAt = null
                return
            }
            if (now - impact >= STILL_MS) {
                impactAt = null
                onFall()
            }
            return
        }

        if (a < 3f) freeFall = true
        if (freeFall && a > 25f) { freeFall = false; impactAt = now }
        if (freeFall && a > 5f && a < 25f) freeFall = false
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun onFall() {
        if (FallAlarm.isRunning) return
        Log.i(TAG, "fall detected: free fall, impact, and still afterwards")
        FallAlarm.start(this)
    }
    override fun onDestroy() { sensorMgr.unregisterListener(this); scope.cancel(); super.onDestroy() }

    private fun hasRequiredPermissions(): Boolean =
        PermissionUtils.hasFallDetectionPermissions(this)
}