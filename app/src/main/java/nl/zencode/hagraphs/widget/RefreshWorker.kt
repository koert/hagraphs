package nl.zencode.hagraphs.widget

import android.content.Context
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import nl.zencode.hagraphs.data.HaClient
import nl.zencode.hagraphs.data.HaException
import nl.zencode.hagraphs.data.Store

/**
 * Fetches history for one widget, or for all of them.
 *
 * There is deliberately no network constraint: Android only counts a network as connected when it
 * reaches the internet, and Home Assistant may well live on a network that does not.
 */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val only = inputData.getInt(KEY_WIDGET, 0)
        val ids = if (only != 0) intArrayOf(only) else WidgetUpdater.widgetIds(applicationContext)
        ids.forEach { refresh(it) }
        return Result.success() // A failure is shown in the widget; the next period tries again.
    }

    private suspend fun refresh(id: Int) {
        val store = Store(applicationContext)
        val config = store.config(id) ?: return
        try {
            val connection = store.connection
                ?: throw HaException("Open HAgraphs to connect to Home Assistant.")
            val graph = HaClient(connection).history(config.entities, config.hours)
            // The settings may have changed, or the widget been removed, in the meantime.
            if (store.config(id) != config) return
            store.saveGraph(id, graph)
            store.setFailure(id, null)
        } catch (e: HaException) {
            if (store.config(id) != config) return
            store.setFailure(id, e.message)
        }
        WidgetUpdater.update(applicationContext, id)
    }

    companion object {
        private const val KEY_WIDGET = "widget"
        private const val PERIODIC = "refresh"

        /** Android allows periodic work at most every 15 minutes. */
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES).build(),
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }

        fun refreshNow(context: Context, id: Int) {
            val request = OneTimeWorkRequestBuilder<RefreshWorker>().setInputData(workDataOf(KEY_WIDGET to id))
            // Before Android 12 expedited work would need a foreground notification.
            if (Build.VERSION.SDK_INT >= 31) {
                request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            WorkManager.getInstance(context)
                .enqueueUniqueWork("refresh_$id", ExistingWorkPolicy.REPLACE, request.build())
        }
    }
}
