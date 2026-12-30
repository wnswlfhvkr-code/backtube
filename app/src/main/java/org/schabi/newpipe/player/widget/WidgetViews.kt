package org.schabi.newpipe.player.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.util.Log
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.createBitmap
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.R
import org.schabi.newpipe.player.PlayerType

internal object WidgetViews {
    private const val TAG = "PlaybackWidget"

    // A tall 4x1 row on Launcher3 can already measure 124dp.
    private const val EXPANDED_HEIGHT = 132
    private const val ART_SIZE = 144

    fun ids(context: Context): IntArray = try {
        AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, PlaybackWidgetProvider::class.java))
    } catch (error: RuntimeException) {
        Log.w(TAG, "Cannot query widget host", error)
        intArrayOf()
    }

    fun update(context: Context, ids: IntArray, state: WidgetPlayback?, sessionId: Long = 0) {
        if (ids.isEmpty()) return
        try {
            val manager = AppWidgetManager.getInstance(context)
            // Bound the bitmap once, regardless of launcher count, layout and display density.
            val cover = state?.artwork?.takeUnless { it.isRecycled }?.let { roundedCover(it) }
            fun views(expanded: Boolean) = if (state == null) {
                idle(context, expanded)
            } else {
                playback(context, state, sessionId, cover, expanded)
            }
            val compact = views(false)
            val expanded by lazy { views(true) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.updateAppWidget(
                    ids,
                    RemoteViews(mapOf(SizeF(180f, 36f) to compact, SizeF(180f, EXPANDED_HEIGHT.toFloat()) to expanded))
                )
            } else {
                // Legacy hosts report portrait and landscape heights per widget instance.
                for (id in ids) {
                    val options = manager.getAppWidgetOptions(id)
                    val low = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
                    val high = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, low)
                    val views = when {
                        low >= EXPANDED_HEIGHT -> expanded
                        high >= EXPANDED_HEIGHT -> RemoteViews(compact, expanded)
                        else -> compact
                    }
                    manager.updateAppWidget(id, views)
                }
            }
        } catch (error: RuntimeException) {
            // Losing a widget host must not interrupt playback or service teardown.
            Log.w(TAG, "Cannot update widget", error)
        }
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent.makeMainActivity(ComponentName(context, MainActivity::class.java)),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun button(context: Context, command: WidgetCommand, sessionId: Long): PendingIntent {
        val intent = Intent(context, PlaybackWidgetProvider::class.java)
            .setAction(command.name)
            .putExtra(PlaybackWidgetProvider.SESSION_ID, sessionId)
        return PendingIntent.getBroadcast(context, sessionId.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE)
    }

    fun idle(context: Context, expanded: Boolean): RemoteViews {
        val layout = if (expanded) R.layout.widget_idle_expanded else R.layout.widget_idle
        return RemoteViews(context.packageName, layout).apply {
            setOnClickPendingIntent(R.id.widget_root, openApp(context))
            setSubtitleVisibility(context, expanded)
        }
    }

    private fun RemoteViews.setSubtitleVisibility(context: Context, expanded: Boolean) {
        val largeText = context.resources.configuration.fontScale > 1.4f
        setViewVisibility(R.id.widget_subtitle, if (largeText && !expanded) View.GONE else View.VISIBLE)
    }

    fun playback(
        context: Context,
        state: WidgetPlayback,
        sessionId: Long,
        artwork: Bitmap?,
        expanded: Boolean
    ): RemoteViews {
        val layout = if (expanded) R.layout.widget_playback_expanded else R.layout.widget_playback
        val title = state.title.ifBlank { context.getString(R.string.unknown_content) }
        val mode = context.getString(
            when (state.mode) {
                PlayerType.MAIN -> if (state.listening) R.string.listening_mode_on else R.string.video
                PlayerType.AUDIO -> R.string.controls_background_title
                PlayerType.POPUP -> R.string.controls_popup_title
            }
        )
        val subtitle = state.subtitle.ifBlank { mode }
        val (icon, description) = when (state.transport) {
            WidgetTransport.PLAY -> R.drawable.ic_play_arrow to R.string.play
            WidgetTransport.PAUSE -> R.drawable.ic_pause to R.string.pause
            WidgetTransport.REPLAY -> R.drawable.ic_replay to R.string.replay
        }
        return RemoteViews(context.packageName, layout).apply {
            setTextViewText(R.id.widget_title, title)
            setTextViewText(R.id.widget_subtitle, subtitle)
            setSubtitleVisibility(context, expanded)
            setContentDescription(R.id.widget_track, context.getString(R.string.widget_open_track, title, subtitle))
            setOnClickPendingIntent(R.id.widget_track, openApp(context))
            if (artwork == null) {
                setImageViewResource(R.id.widget_artwork, R.drawable.widget_cover)
            } else {
                setImageViewBitmap(R.id.widget_artwork, artwork)
            }
            setImageViewResource(R.id.widget_toggle, icon)
            setContentDescription(R.id.widget_toggle, context.getString(description))
            setOnClickPendingIntent(R.id.widget_previous, button(context, WidgetCommand.PREVIOUS, sessionId))
            setOnClickPendingIntent(R.id.widget_toggle, button(context, WidgetCommand.TOGGLE, sessionId))
            setOnClickPendingIntent(R.id.widget_next, button(context, WidgetCommand.NEXT, sessionId))
            setBoolean(R.id.widget_next, "setEnabled", state.canSkipNext)
            setInt(R.id.widget_next, "setImageAlpha", if (state.canSkipNext) 255 else 85)
            if (expanded) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setViewLayoutWidth(R.id.widget_artwork, 64f, TypedValue.COMPLEX_UNIT_DIP)
                }
                setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextViewText(R.id.widget_mode, mode)
                setTextViewText(R.id.widget_position, context.getString(R.string.widget_position, state.position, state.count))
                setContentDescription(
                    R.id.widget_position,
                    context.getString(R.string.widget_position_description, state.position, state.count)
                )
                setOnClickPendingIntent(R.id.widget_stop, button(context, WidgetCommand.STOP, sessionId))
            }
        }
    }

    private fun roundedCover(source: Bitmap): Bitmap {
        val edge = ART_SIZE.toFloat()
        val scale = edge / minOf(source.width, source.height)
        val crop = Matrix().apply {
            setScale(scale, scale)
            postTranslate((edge - source.width * scale) / 2, (edge - source.height * scale) / 2)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(crop) }
        }
        return createBitmap(ART_SIZE, ART_SIZE).apply {
            Canvas(this).drawRoundRect(0f, 0f, edge, edge, edge / 4, edge / 4, paint)
        }
    }
}
