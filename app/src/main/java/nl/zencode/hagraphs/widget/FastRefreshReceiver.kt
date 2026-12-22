package nl.zencode.hagraphs.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nl.zencode.hagraphs.data.Store

/**
 * Refreshes widgets more often than WorkManager allows, with a chain of exact alarms. The alarms
 * do not wake the phone: while it sleeps they wait, and the first one fires when it wakes up.
 */
class FastRefreshReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) {
            // Replace the inexact alarms set before.
            val store = Store(context)
            WidgetUpdater.widgetIds(context).filter { store.config(it)?.isFast == true }.forEach { schedule(context, it) }
            return
        }
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (Store(context).config(id)?.isFast != true) return // Changed or removed in the meantime.
        // The next one first, so that a slow server does not stretch the interval.
        schedule(context, id)
        if (!running.add(id)) return // The previous refresh is still waiting for the server.
        val pending = goAsync()
        scope.launch {
            try {
                // Well within the time Android gives a background broadcast.
                withTimeoutOrNull(50_000) { RefreshWorker.refresh(context.applicationContext, id) }
            } finally {
                running.remove(id)
                pending.finish()
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val running: MutableSet<Int> = Collections.synchronizedSet(HashSet())

        /** Sets the alarm for the widget's next refresh, replacing an earlier one. */
        fun schedule(context: Context, id: Int) {
            val config = Store(context).config(id) ?: return
            val manager = context.getSystemService(AlarmManager::class.java)
            val at = System.currentTimeMillis() + config.refreshSeconds * 1000L
            val intent = alarmIntent(context, id)
            if (canScheduleExact(context)) {
                manager.setExact(AlarmManager.RTC, at, intent)
            } else {
                manager.set(AlarmManager.RTC, at, intent) // Android may deliver it minutes late.
            }
        }

        fun cancel(context: Context, id: Int) {
            context.getSystemService(AlarmManager::class.java).cancel(alarmIntent(context, id))
        }

        /** Without this permission, which the user grants, fast refreshes come late. */
        fun canScheduleExact(context: Context): Boolean =
            Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

        private fun alarmIntent(context: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
            context, id,
            Intent(context, FastRefreshReceiver::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
