package com.seniorenlauncher.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * The quarter-hourly look at whether she is in church.
 *
 * Its own worker rather than a passenger on the relay poll, because that one only runs when a relay
 * is configured and the phone has a network: the ringer must come back on the walk home whether or
 * not her sons' server is reachable. It costs a wake-up every fifteen minutes and reads a position
 * the phone already had, so there is no fix to pay for.
 */
class QuietZoneWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        runCatching { QuietZone.evaluate(applicationContext) }
        return Result.success()
    }

    companion object {
        private const val WORK = "quiet-zone"

        /** WorkManager's floor, and the same quarter hour the owner chose for everything else. */
        private const val MINUTES = 15L

        fun schedule(context: Context) {
            val work = PeriodicWorkRequestBuilder<QuietZoneWorker>(MINUTES, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, work)
        }
    }
}
