package com.seniorenlauncher.service

import android.content.Context
import android.location.Location
import android.media.AudioManager
import android.util.Log
import com.seniorenlauncher.LauncherApp
import com.seniorenlauncher.remote.PhoneState

/**
 * Church.
 *
 * The one place the owner named where the phone should stop ringing, and the one thing the volume
 * guard would otherwise make impossible: she cannot turn the ringer down herself any more, and
 * nobody is going to text her sons from a pew. The phone already reports where it is every quarter
 * of an hour, so it can see for itself that it is in the church and drop to vibration, then put the
 * ring back when it leaves. Vibration rather than silence because she is hard of hearing and the
 * buzz against her is the only channel left once sound is gone.
 *
 * What it will not do:
 *
 *  - guess. A position older than [FRESH_FIX_MS] decides nothing, because acting on a stale fix
 *    means a phone that stays on vibration in her kitchen.
 *  - stay quiet forever. If the zone is left without us ever seeing a fix outside it -- she goes
 *    home through a dead spot, the phone sleeps through the walk -- the ring comes back by itself
 *    after [MAX_QUIET_MS]. A mass is an hour.
 *  - overrule her sons. It only ever undoes the vibration it set itself: a caregiver who sent
 *    #STIL on purpose keeps it until he sends #STIL UIT.
 *
 * The position is the one the phone already has. Nothing here turns the GPS on.
 */
object QuietZone {

    private const val TAG = "QuietZone"

    /** The default circle around a church, in metres. A building plus its doorway. */
    const val DEFAULT_RADIUS_M = 150

    /** How old a fix may be and still decide anything. */
    private const val FRESH_FIX_MS = 20L * 60 * 1000

    /** How long the phone may stay on vibration for this before it gives up and rings again. */
    private const val MAX_QUIET_MS = 3L * 60 * 60 * 1000

    /**
     * Look at where the phone is and decide whether it should be ringing. Called from the
     * quarter-hourly worker, at boot, and whenever a caregiver moves the zone.
     */
    suspend fun evaluate(context: Context) {
        val app = context.applicationContext
        val repository = LauncherApp.instance.settingsRepository
        val quietSince = runCatching { repository.quietSince() }.getOrNull()
        val zone = runCatching { repository.quietZone() }.getOrNull()

        if (zone == null) {
            if (quietSince != null) leave(app, "the zone was removed")
            return
        }

        if (quietSince != null && System.currentTimeMillis() - quietSince > MAX_QUIET_MS) {
            leave(app, "three hours is longer than any mass")
            return
        }

        val fix = PhoneState.lastKnownLocation(app)
        if (fix == null || System.currentTimeMillis() - fix.time > FRESH_FIX_MS) {
            Log.i(TAG, "no position fresh enough to decide; leaving the ringer as it is")
            return
        }

        val (latitude, longitude, radius) = zone
        val metres = FloatArray(1)
        Location.distanceBetween(fix.latitude, fix.longitude, latitude, longitude, metres)
        val inside = metres[0] <= radius

        when {
            inside && quietSince == null -> enter(app, metres[0].toInt())
            !inside && quietSince != null -> leave(app, "${metres[0].toInt()} m away from it")
        }
    }

    private suspend fun enter(context: Context, metres: Int) {
        Log.i(TAG, "inside the quiet zone ($metres m); vibration only")
        VolumeGuard.pinRingerMode(context, AudioManager.RINGER_MODE_VIBRATE)
        LauncherApp.instance.settingsRepository.setQuietSince(System.currentTimeMillis())
    }

    private suspend fun leave(context: Context, why: String) {
        Log.i(TAG, "out of the quiet zone ($why); ringing again")
        VolumeGuard.pinRingerMode(context, AudioManager.RINGER_MODE_NORMAL)
        LauncherApp.instance.settingsRepository.setQuietSince(null)
    }
}
