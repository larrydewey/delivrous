package dev.delivrous.engine.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** The app provides the checker, so this module needs no dependency injection framework. */
interface UpdateCheckerProvider {
    suspend fun runUpdateCheck(): CheckSummary
}

/** The periodic background check. */
class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val provider = applicationContext as? UpdateCheckerProvider ?: return Result.failure()
        val summary = provider.runUpdateCheck()
        return if (summary.failed > 0 && summary.checked == summary.failed) Result.retry() else Result.success()
    }
}

/** Schedules the background check: every 2 hours on unmetered networks unless the user changes it. */
object CheckScheduler {
    const val WORK_NAME = "update-check"

    fun schedule(context: Context, intervalHours: Int, unmeteredOnly: Boolean) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<CheckWorker>(intervalHours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
