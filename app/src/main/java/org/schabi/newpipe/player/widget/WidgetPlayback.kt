package org.schabi.newpipe.player.widget

import android.graphics.Bitmap
import com.google.android.exoplayer2.Player as Engine
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.PlayerType

internal enum class WidgetTransport { PLAY, PAUSE, REPLAY }

/** A transient view of the queue. Nothing is restored from disk on a launcher update. */
internal data class WidgetPlayback(
    val title: String,
    val subtitle: String,
    val artwork: Bitmap?,
    val position: Int,
    val count: Int,
    val mode: PlayerType,
    val transport: WidgetTransport,
    val canSkipNext: Boolean,
    val listening: Boolean = false
) {
    companion object {
        fun read(player: Player, showArtwork: Boolean): WidgetPlayback? {
            val engine = player.exoPlayer ?: return null
            val queue = player.playQueue ?: return null
            val item = queue.item ?: return null
            val index = queue.index
            val count = queue.size()
            // MediaSession.stop() can leave a queue, old metadata and playWhenReady behind.
            if (engine.playbackState == Engine.STATE_IDLE || engine.mediaItemCount == 0 ||
                index !in 0 until count
            ) {
                return null
            }

            val transport = when {
                engine.playbackState == Engine.STATE_ENDED -> WidgetTransport.REPLAY
                engine.playWhenReady -> WidgetTransport.PAUSE
                else -> WidgetTransport.PLAY
            }
            // Queue selections and ExoPlayer transitions arrive independently.
            val metadata = player.currentMetadata?.takeIf {
                engine.currentMediaItemIndex == index && player.currentItem === item &&
                    it.serviceId == item.serviceId && it.streamUrl == item.url
            }
            // Minimizing a video can disable its renderers without replacing the main player.
            val surface = player.playerType
            val listening = player.isListeningMode
            val minimized = surface == PlayerType.MAIN && !listening && player.isAudioOnly
            return WidgetPlayback(
                title = metadata?.title?.ifBlank { null } ?: item.title,
                subtitle = metadata?.uploaderName?.ifBlank { null } ?: item.uploader,
                artwork = if (metadata != null && showArtwork) player.thumbnail else null,
                position = index + 1,
                count = count,
                mode = if (minimized) PlayerType.AUDIO else surface,
                listening = listening,
                transport = transport,
                canSkipNext = index < count - 1 || !queue.isOfflineOnly ||
                    (queue.isComplete && engine.repeatMode == Engine.REPEAT_MODE_ALL)
            )
        }
    }
}

internal enum class WidgetCommand {
    PREVIOUS,
    TOGGLE,
    NEXT,
    STOP;

    fun dispatch(player: Player) {
        // Recheck at click time: the launcher may still have an old RemoteViews instance.
        val current = WidgetPlayback.read(player, false) ?: return
        when (this) {
            PREVIOUS -> player.playPrevious()
            TOGGLE -> player.playPause()
            NEXT -> if (current.canSkipNext) player.playNext()
            STOP -> player.onPlaybackShutdown()
        }
    }
}
