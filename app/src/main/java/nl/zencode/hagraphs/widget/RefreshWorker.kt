package nl.zencode.hagraphs.widget

import android.content.Context
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import nl.zencode.hagraphs.data.HaClient
import nl.zencode.hagraphs.data.HaException
import nl.zencode.hagraphs.data.Store

/**
 * Fetches history for one widget. Every widget has its own periodic work, at its own interval.
 * Widgets that refresh faster than periodic work can are refreshed by [FastRefreshReceiver]; their
 * periodic work runs every 15 minutes and restarts those alarms, which do not survive a reboot.
 *
 * There is deliberately no network constraint: Android only counts a network as connected when it
 * reaches the internet, and Home Assistant may well live on a network that does not.
 */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getInt(KEY_WIDGET, 0)
        refresh(applicationContext, id)
        if (Store(applicationContext).config(id)?.isFast == true) FastRefreshReceiver.schedule(applicationContext, id)
        return Result.success() // A failure is shown in the widget; the next period tries again.
    }

    companion object {
        private const val KEY_WIDGET = "widget"

        /**
         * Fetching a long history every few seconds would burden Home Assistant, so in between
         * only the current values are fetched and added to the stored graph.
         */
        private const val HISTORY_MAX_AGE = 15 * 60_000L

        suspend fun refresh(context: Context, id: Int) {
            val store = Store(context)
            val config = store.config(id) ?: return
            try {
                val connection = store.connection
                    ?: throw HaException("Open HAgraphs to connect to Home Assistant.")
                val client = HaClient(connection)
                val now = System.currentTimeMillis()
                val stored = store.graph(id)
                val recent = stored != null && now - store.historyTime(id) in 0..<HISTORY_MAX_AGE
                val graph = if (recent) {
                    stored.advance(client.currentValues(config.entities), now, config.hours)
                } else {
                    client.history(config.entities, config.hours)
                }
                // The settings may have changed, or the widget been removed, in the meantime.
                if (store.config(id) != config) return
                store.saveGraph(id, graph)
                if (!recent) store.setHistoryTime(id, now)
                store.setFailure(id, null)
            } catch (e: HaException) {
                if (store.config(id) != config) return
                store.setFailure(id, e.message)
            }
            WidgetUpdater.update(context, id)
        }

        /** Starts periodic refreshes of a widget, or leaves them alone if they are already scheduled. */
        fun schedule(context: Context, id: Int) = schedule(context, id, ExistingPeriodicWorkPolicy.KEEP)

        /** Applies a changed interval. */
        fun reschedule(context: Context, id: Int) = schedule(context, id, ExistingPeriodicWorkPolicy.UPDATE)

        private fun schedule(context: Context, id: Int, policy: ExistingPeriodicWorkPolicy) {
            val config = Store(context).config(id) ?: return
            val seconds = maxOf(config.refreshSeconds.toLong(), PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS / 1000)
            val request = PeriodicWorkRequestBuilder<RefreshWorker>(seconds, TimeUnit.SECONDS)
                .setInputData(workDataOf(KEY_WIDGET to id))
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(periodicName(id), policy, request)
            if (config.isFast) FastRefreshReceiver.schedule(context, id) else FastRefreshReceiver.cancel(context, id)
        }

        fun cancel(context: Context, id: Int) {
            WorkManager.getInstance(context).cancelUniqueWork(periodicName(id))
            FastRefreshReceiver.cancel(context, id)
        }

        /** Earlier versions refreshed all widgets from a single periodic work. */
        fun cancelShared(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork("refresh")
        }

        private fun periodicName(id: Int) = "periodic_$id"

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
