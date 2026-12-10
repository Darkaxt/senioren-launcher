package com.seniorenlauncher.remote

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * The only thing that ever opens the socket.
 *
 * There are exactly two reasons to be on the relay, and both of them end: a caregiver rang the
 * doorbell by text, or the quarter of an hour is up. Neither is a service, and neither leaves a
 * notification sitting on her screen -- a permanent "conectado" she cannot dismiss would be one
 * more thing on a phone that is meant to have four.
 *
 * WorkManager rather than an alarm and a service of our own because it already owns the two hard
 * parts: it survives a reboot without a boot receiver of its own, and it knows how to be expedited
 * while the phone is dozing, which is exactly what a doorbell needs.
 */
class RemoteWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val reason = runCatching {
            RemoteChannel.Reason.valueOf(inputData.getString(KEY_REASON) ?: RemoteChannel.Reason.POLL.name)
        }.getOrDefault(RemoteChannel.Reason.POLL)

        if (!RemoteConfig.isConfigured(applicationContext)) {
            Log.i(TAG, "no relay configured; nothing to do")
            return Result.success()
        }

        val carried = RemoteChannel.visit(applicationContext, reason)
        return when {
            carried != null -> {
                Log.i(TAG, "visit over $reason carried $carried command(s)")
                Result.success()
            }
            // Out of signal, or the relay is down. The poll comes round again in a quarter of an
            // hour and SMS works either way, so a retry here would only wake the phone twice for
            // the same nothing. A doorbell is worth exactly one retry, because somebody is waiting.
            reason == RemoteChannel.Reason.DOORBELL && runAttemptCount < 1 -> {
                Log.i(TAG, "doorbell could not reach the relay; one retry")
                Result.retry()
            }
            else -> {
                Log.i(TAG, "relay unreachable over $reason; leaving it to the next poll")
                Result.success()
            }
        }
    }

    companion object {

        private const val TAG = "RemoteWorker"
        private const val KEY_REASON = "reason"

        private const val POLL_WORK = "remote-poll"
        private const val DOORBELL_WORK = "remote-doorbell"

        /**
         * The soft poll, every quarter of an hour.
         *
         * The owner's number. It is the longest a son should have to wait to find out that the
         * phone is on 4% or that she is not where she was, and it is short enough that the answer
         * is still true when he reads it. WorkManager will not go below fifteen minutes anyway.
         */
        private const val POLL_MINUTES = 15L

        /** Start, or leave running, the quarter-hourly poll. Safe to call on every launch. */
        fun schedulePoll(context: Context) {
            if (!RemoteConfig.isConfigured(context)) return
            val work = PeriodicWorkRequestBuilder<RemoteWorker>(POLL_MINUTES, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_REASON to RemoteChannel.Reason.POLL.name))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(POLL_WORK, ExistingPeriodicWorkPolicy.KEEP, work)
        }

        /**
         * A caregiver rang. Go now.
         *
         * Expedited, because the whole point of the text was to get the phone online within
         * seconds rather than within the quarter hour. [OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST]
         * means that when the system has had enough of us being in a hurry, the visit still
         * happens, just later -- which is better than dropping it, since the caregiver has already
         * spent his text.
         */
        fun ringDoorbell(context: Context) {
            if (!RemoteConfig.isConfigured(context)) return
            val work = OneTimeWorkRequestBuilder<RemoteWorker>()
                .setInputData(workDataOf(KEY_REASON to RemoteChannel.Reason.DOORBELL.name))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                // REPLACE, not APPEND: two doorbells in a row are one caregiver pressing twice,
                // and the second visit would find the queue the first one already emptied.
                .enqueueUniqueWork(DOORBELL_WORK, ExistingWorkPolicy.REPLACE, work)
        }
    }
}
