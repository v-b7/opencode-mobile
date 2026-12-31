package ai.opencode.feature.system.updates

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.sharing.shared
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Background update check: follows Settings → Updates (auto check, frequency, notify, Wi-Fi download). */
class UpdateCheckWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val client = dependency(UpdateClient)
        try {
            val release = client.checkIfDue() ?: return Result.success()
            UpdateNotifications.notifyIfNeeded(applicationContext, release, ready = client.state.value is UpdateState.ReadyToInstall)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
        }
        return Result.success()
    }
}

/** Schedules or cancels the periodic update check from the saved settings. */
object UpdateScheduler {
    private const val WORK = "app-update-check"

    fun schedule(context: Context) {
        val manager = WorkManager.getInstance(context)
        if (!shared(UpdateKeys.autoCheck).value) {
            manager.cancelUniqueWork(WORK)
            return
        }
        val hours = shared(UpdateKeys.frequency).value.hours
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(hours, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
