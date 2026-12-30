package org.schabi.newpipe.player.widget

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.android.exoplayer2.Player as Engine
import io.reactivex.rxjava3.disposables.Disposable
import java.lang.ref.WeakReference
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.playqueue.PlayQueueEvent
import org.schabi.newpipe.player.ui.PlayerUi

/** Owned by Player, including when no Activity is bound to PlayerService. */
internal class WidgetPlayerUi(player: Player) :
    PlayerUi(player),
    SharedPreferences.OnSharedPreferenceChangeListener {
    private val handler = Handler(Looper.getMainLooper())
    private var ids = intArrayOf()
    private var previous: WidgetPlayback? = null
    private var queueEvents: Disposable? = null
    private val showCover = context.getString(R.string.show_thumbnail_key)
    private val quality = context.getString(R.string.image_quality_key)
    private val noImages = context.getString(R.string.image_quality_none_key)
    var sessionId = 0L
        private set

    private val listener = object : Engine.Listener {
        override fun onEvents(engine: Engine, events: Engine.Events) {
            if (events.containsAny(
                    Engine.EVENT_PLAYBACK_STATE_CHANGED,
                    Engine.EVENT_PLAY_WHEN_READY_CHANGED,
                    Engine.EVENT_MEDIA_ITEM_TRANSITION,
                    Engine.EVENT_TIMELINE_CHANGED,
                    Engine.EVENT_REPEAT_MODE_CHANGED
                )
            ) {
                invalidate()
            }
        }
    }

    override fun initPlayback() {
        active = WeakReference(this)
        sessionId = SystemClock.elapsedRealtimeNanos()
        refresh()
    }

    /** Re-query placement only on widget lifecycle events, never on position ticks. */
    fun refresh() {
        val wasEmpty = ids.isEmpty()
        ids = WidgetViews.ids(context)
        if (ids.isEmpty()) {
            if (!wasEmpty) unsubscribe()
            return
        }
        if (wasEmpty) {
            player.exoPlayer.addListener(listener)
            player.prefs.registerOnSharedPreferenceChangeListener(this)
            queueEvents = player.playQueue?.broadcastReceiver
                ?.filter { it !is PlayQueueEvent.RecoveryEvent }
                ?.subscribe({ invalidate() }, { Log.w(TAG, "Widget queue detached", it) })
        }
        refreshResources()
    }

    // Font scale and translated labels can change while playback remains paused.
    fun refreshResources() = render(force = true)

    private fun unsubscribe() {
        handler.removeCallbacks(draw)
        player.exoPlayer.removeListener(listener)
        player.prefs.unregisterOnSharedPreferenceChangeListener(this)
        queueEvents?.dispose()
        queueEvents = null
        previous = null
    }

    override fun destroyPlayer() {
        if (current !== this) return
        active.clear()
        if (ids.isNotEmpty()) {
            unsubscribe()
            WidgetViews.update(context, ids, null)
            ids = intArrayOf()
        }
    }

    override fun setupAfterIntent() = invalidate()

    override fun onListeningModeChanged() = invalidate()

    override fun onMetadataChanged(info: StreamInfo) = invalidate()

    override fun onThumbnailLoaded(bitmap: Bitmap?) = invalidate()

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        if (key == null || key == showCover || key == quality) invalidate()
    }

    fun click(command: WidgetCommand) {
        if (ids.isEmpty()) return
        command.dispatch(player)
        invalidate()
    }

    // Coalesce queue, metadata, artwork and engine changes in the same main-loop turn.
    private val draw = Runnable { render(force = false) }

    fun invalidate() {
        if (ids.isNotEmpty()) {
            handler.removeCallbacks(draw)
            handler.post(draw)
        }
    }

    private fun render(force: Boolean) {
        if (current !== this || ids.isEmpty()) return
        val prefs = player.prefs
        val artwork = prefs.getBoolean(showCover, true) && prefs.getString(quality, null) != noImages
        val state = WidgetPlayback.read(player, artwork)
        if (force || previous != state) {
            WidgetViews.update(context, ids, state, sessionId)
            previous = state
        }
    }

    companion object {
        private const val TAG = "PlaybackWidget"

        // The service is the sole owner. A launcher event must never start or bind it.
        private var active = WeakReference<WidgetPlayerUi>(null)
        val current: WidgetPlayerUi? get() = active.get()
    }
}
