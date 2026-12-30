package org.schabi.newpipe.player.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle

/** All lifecycle broadcasts are read-only. Only an explicit button press can control playback. */
class PlaybackWidgetProvider : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        val command = WidgetCommand.entries.firstOrNull { it.name == intent.action }
        when {
            command != null -> {
                val ui = WidgetPlayerUi.current
                if (ui != null && ui.sessionId == intent.getLongExtra(SESSION_ID, -1L)) {
                    ui.click(command)
                } else {
                    // A cached button can survive a process or queue replacement.
                    refresh(context)
                }
            }

            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED -> refresh(context)

            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        options: Bundle
    ) = refresh(context)

    override fun onDeleted(context: Context, ids: IntArray) = refresh(context)

    private fun refresh(context: Context) {
        val ui = WidgetPlayerUi.current
        if (ui == null) {
            WidgetViews.update(context, WidgetViews.ids(context), null)
        } else {
            ui.refresh()
        }
    }

    internal companion object {
        const val SESSION_ID = "playback_widget_session"
    }
}
