package nl.zencode.hagraphs.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import nl.zencode.hagraphs.data.Store

open class GraphWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_REFRESH) {
            val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                WidgetUpdater.showRefreshing(context, id)
                RefreshWorker.refreshNow(context, id)
            }
        } else {
            super.onReceive(context, intent)
        }
    }

    /**
     * Only draws what is stored and does not start a refresh: WorkManager can itself trigger
     * this broadcast when it runs one-time work, which would then loop forever.
     */
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        RefreshWorker.cancelShared(context)
        ids.forEach {
            RefreshWorker.schedule(context, it)
            WidgetUpdater.update(context, it)
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        WidgetUpdater.update(context, id)

    override fun onDeleted(context: Context, ids: IntArray) {
        val store = Store(context)
        ids.forEach {
            RefreshWorker.cancel(context, it)
            store.deleteWidget(it)
        }
    }

    companion object {
        /** Sent to this class for widgets of every kind. */
        const val ACTION_REFRESH = "nl.zencode.hagraphs.REFRESH"
    }
}
