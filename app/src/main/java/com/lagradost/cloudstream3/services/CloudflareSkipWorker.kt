package com.lagradost.cloudstream3.services

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lagradost.cloudstream3.network.CloudflarePass
import com.lagradost.cloudstream3.utils.FeatureFlags
import java.util.concurrent.TimeUnit

/**
 * The scheduled Cloudflare skip, and the episode check that follows it.
 *
 * He asked for two intervals on the new-episode page: how often to update new episodes, and how
 * often to do the skip. The order is the point: the skip runs first, and the episode update runs an
 * hour after it, so the check asks sites that have just been cleared instead of meeting a challenge
 * and reporting nothing new.
 *
 * The skip only runs while the Cloudflare switch is on. With it off the worker does nothing and no
 * episode check is queued after it, because the episode schedule has its own interval and this must
 * not become a second one.
 */
class CloudflareSkipWorker(context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {
    companion object {
        /** How often the skip runs, in hours. His number, from the new-episode page. */
        const val KEY_SKIP_HOURS = "cloudflare_skip_hours"
        const val DEFAULT_SKIP_HOURS = 11
        const val WORK_NAME = "work_cloudflare_skip"

        /** The one-off episode check the skip queues an hour after itself. */
        const val EPISODE_AFTER_SKIP_WORK_NAME = "work_subscription_after_skip"

        /** How long after the skip the episode check runs. */
        private const val EPISODE_DELAY_HOURS = 1L

        fun skipHours(context: Context): Int =
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
                .getInt(KEY_SKIP_HOURS, DEFAULT_SKIP_HOURS).coerceIn(1, 168)

        fun enqueuePeriodicWork(context: Context?) {
            if (context == null) return
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val work = PeriodicWorkRequest.Builder(
                CloudflareSkipWorker::class.java,
                skipHours(context).toLong(),
                TimeUnit.HOURS
            )
                .addTag(WORK_NAME)
                .setConstraints(constraints)
                .build()
            // UPDATE, not KEEP: the same rule the episode schedule already follows, so the number he
            // sets on the page takes effect instead of the first schedule running for ever.
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                work
            )
        }

        /** Stops the schedule, so turning the switch off also stops the skipping. */
        fun cancel(context: Context?) {
            if (context == null) return
            runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME) }
            runCatching {
                WorkManager.getInstance(context).cancelUniqueWork(EPISODE_AFTER_SKIP_WORK_NAME)
            }
        }

        /** The episode check, an hour after the skip that cleared the sites. */
        private fun enqueueEpisodeUpdateAfterSkip(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val work = OneTimeWorkRequestBuilder<SubscriptionWorkManager>()
                .addTag(SubscriptionWorkManager::class.java.simpleName)
                .setInitialDelay(EPISODE_DELAY_HOURS, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            // REPLACE: one skip, one episode check after it. Two skips inside the hour must not
            // leave two checks queued.
            WorkManager.getInstance(context).enqueueUniqueWork(
                EPISODE_AFTER_SKIP_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                work
            )
        }
    }

    override suspend fun doWork(): Result {
        if (!FeatureFlags.isOn(FeatureFlags.CLOUDFLARE_CHECK)) return Result.success()
        // Only a skip that really ran is followed by an episode check. The pass is one per
        // process, so a run the launch pass already spent is refused here, and queueing the check
        // after a skip that did not happen would ask uncleared sites an hour later for nothing.
        val ran = runCatching { CloudflarePass.runPass({ }) }.getOrDefault(false)
        if (ran) runCatching { enqueueEpisodeUpdateAfterSkip(applicationContext) }
        return Result.success()
    }
}
