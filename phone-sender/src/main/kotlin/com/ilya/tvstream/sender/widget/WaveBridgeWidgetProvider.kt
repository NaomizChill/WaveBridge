package com.ilya.tvstream.sender.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.StartCaptureTrampolineActivity
import com.ilya.tvstream.sender.service.SenderForegroundService

class WaveBridgeWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            updateWidget(context, appWidgetManager, appWidgetId)
        }
    }

    companion object {
        internal fun buildWidgetRemoteViews(
            context: Context,
            isStreaming: Boolean,
            tvName: String?
        ): RemoteViews {
            val cleanTvName = tvName?.trim()?.takeIf { it.isNotEmpty() }
            val views = RemoteViews(context.packageName, R.layout.wavebridge_widget_1x1)

            val bgRes = if (isStreaming) {
                R.drawable.bg_wavebridge_widget_active
            } else {
                R.drawable.bg_wavebridge_widget_idle
            }
            views.setInt(android.R.id.background, "setBackgroundResource", bgRes)

            val iconTint = if (isStreaming) 0xFF91F0D3.toInt() else 0xFFBCE6DA.toInt()
            views.setInt(R.id.widget_icon, "setColorFilter", iconTint)

            val labelColor = if (isStreaming) 0xFFFFFFFF.toInt() else 0xFFEDEFEA.toInt()
            views.setTextColor(R.id.widget_label, labelColor)

            val label = cleanTvName ?: context.getString(
                if (isStreaming) R.string.phone_widget_status_live else R.string.phone_widget_status_ready
            )
            views.setTextViewText(R.id.widget_label, label)
            views.setContentDescription(android.R.id.background, context.getString(R.string.phone_widget_tap_toggle))

            val launchIntent = Intent(context, StartCaptureTrampolineActivity::class.java).apply {
                action = StartCaptureTrampolineActivity.ACTION_WIDGET_TOGGLE
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(StartCaptureTrampolineActivity.EXTRA_TOGGLE_IF_ACTIVE, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                201,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(android.R.id.background, pendingIntent)
            return views
        }

        internal fun updateWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val prefs = context.getSharedPreferences("wavebridge_sender", Context.MODE_PRIVATE)
            val isStreaming = SenderForegroundService.isStreamingGlobal
            val tvName = SenderForegroundService.activeReceiverNameGlobal
                ?: prefs.getString("last_tv_name", null)?.takeIf { it.isNotBlank() }
                ?: prefs.getString("manual_lan_ip", null)?.takeIf { it.isNotBlank() }
            val views = buildWidgetRemoteViews(context, isStreaming = isStreaming, tvName = tvName)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        fun requestUpdateAll(context: Context) {
            runCatching {
                val manager = AppWidgetManager.getInstance(context)
                val component = ComponentName(context, WaveBridgeWidgetProvider::class.java)
                val ids = manager.getAppWidgetIds(component)
                for (id in ids) {
                    updateWidget(context, manager, id)
                }
            }
        }
    }
}
