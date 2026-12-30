package org.schabi.newpipe.player.widget

import android.graphics.Bitmap
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.Player as Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.PlayerType
import org.schabi.newpipe.player.mediaitem.MediaItemTag
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.playqueue.PlayQueueItem

class WidgetPlaybackTest {
    private val player = mock(Player::class.java)
    private val engine = mock(ExoPlayer::class.java)
    private val queue = mock(PlayQueue::class.java)
    private val item = mock(PlayQueueItem::class.java)
    private val tag = mock(MediaItemTag::class.java)
    private val art = mock(Bitmap::class.java)

    @Before
    fun playing() {
        `when`(player.exoPlayer).thenReturn(engine)
        `when`(player.playQueue).thenReturn(queue)
        `when`(player.currentItem).thenReturn(item)
        `when`(player.playerType).thenReturn(PlayerType.AUDIO)
        `when`(player.currentMetadata).thenReturn(tag)
        `when`(player.thumbnail).thenReturn(art)
        `when`(engine.playbackState).thenReturn(Engine.STATE_READY)
        `when`(engine.playWhenReady).thenReturn(true)
        `when`(engine.mediaItemCount).thenReturn(3)
        `when`(queue.item).thenReturn(item)
        `when`(queue.size()).thenReturn(3)
        `when`(item.title).thenReturn("A")
        `when`(item.uploader).thenReturn("Artist")
        `when`(item.url).thenReturn("file:A")
        `when`(tag.streamUrl).thenReturn("file:A")
        `when`(tag.title).thenReturn("Track A")
        `when`(tag.uploaderName).thenReturn("Artist A")
    }

    @Test
    fun `stop wins over a retained queue title cover and play intent`() {
        `when`(engine.playbackState).thenReturn(Engine.STATE_IDLE)
        assertNull(WidgetPlayback.read(player, true))
    }

    @Test
    fun `empty timeline cannot offer replay after stop`() {
        `when`(engine.playbackState).thenReturn(Engine.STATE_ENDED)
        `when`(engine.mediaItemCount).thenReturn(0)
        assertNull(WidgetPlayback.read(player, true))
    }

    @Test
    fun `a missing queue item hides obsolete metadata`() {
        `when`(queue.item).thenReturn(null)
        assertNull(WidgetPlayback.read(player, true))
    }

    @Test
    fun `buffering follows playback intent and completed items offer replay`() {
        `when`(engine.playbackState).thenReturn(Engine.STATE_BUFFERING)
        assertEquals(WidgetTransport.PAUSE, WidgetPlayback.read(player, true)?.transport)
        `when`(engine.playWhenReady).thenReturn(false)
        assertEquals(WidgetTransport.PLAY, WidgetPlayback.read(player, true)?.transport)
        `when`(engine.playbackState).thenReturn(Engine.STATE_ENDED)
        assertEquals(WidgetTransport.REPLAY, WidgetPlayback.read(player, true)?.transport)
    }

    @Test
    fun `cover preference also hides previously loaded artwork`() {
        assertSame(art, WidgetPlayback.read(player, true)?.artwork)
        assertNull(WidgetPlayback.read(player, false)?.artwork)
        assertEquals("Track A", WidgetPlayback.read(player, false)?.title)
    }

    @Test
    fun `a fast selection never combines new queue title with old cover`() {
        `when`(queue.index).thenReturn(2)
        `when`(item.url).thenReturn("file:C")
        `when`(item.title).thenReturn("Track C")
        val selected = WidgetPlayback.read(player, true)!!
        assertEquals("Track C", selected.title)
        assertEquals("Artist", selected.subtitle)
        assertNull(selected.artwork)
        `when`(engine.currentMediaItemIndex).thenReturn(2)
        assertNull(WidgetPlayback.read(player, true)?.artwork)
    }

    @Test
    fun `offline queue end follows existing next and repeat rules`() {
        `when`(queue.isOfflineOnly).thenReturn(true)
        `when`(queue.isComplete).thenReturn(true)
        `when`(queue.index).thenReturn(2)
        assertFalse(WidgetPlayback.read(player, false)!!.canSkipNext)
        `when`(engine.repeatMode).thenReturn(Engine.REPEAT_MODE_ALL)
        assertTrue(WidgetPlayback.read(player, false)!!.canSkipNext)
        `when`(queue.isOfflineOnly).thenReturn(false)
        `when`(engine.repeatMode).thenReturn(Engine.REPEAT_MODE_OFF)
        assertTrue(WidgetPlayback.read(player, false)!!.canSkipNext)
    }

    @Test
    fun `changing the player surface preserves the current track and play intent`() {
        val first = WidgetPlayback.read(player, true)!!
        `when`(player.playerType).thenReturn(PlayerType.POPUP)
        assertEquals(first.copy(mode = PlayerType.POPUP), WidgetPlayback.read(player, true))
        `when`(player.playerType).thenReturn(PlayerType.MAIN)
        `when`(player.isListeningMode).thenReturn(true)
        assertEquals(first.copy(mode = PlayerType.MAIN, listening = true), WidgetPlayback.read(player, true))
    }

    @Test
    fun `minimizing a video labels the existing queue as background until the video returns`() {
        `when`(player.playerType).thenReturn(PlayerType.MAIN)
        val video = WidgetPlayback.read(player, true)!!
        assertEquals(PlayerType.MAIN, video.mode)
        `when`(player.isAudioOnly).thenReturn(true)
        assertEquals(video.copy(mode = PlayerType.AUDIO), WidgetPlayback.read(player, true))
        `when`(player.playerType).thenReturn(PlayerType.POPUP)
        assertEquals(video.copy(mode = PlayerType.POPUP), WidgetPlayback.read(player, true))
        `when`(player.playerType).thenReturn(PlayerType.MAIN)
        `when`(player.isListeningMode).thenReturn(true)
        assertEquals(video.copy(listening = true), WidgetPlayback.read(player, true))
        `when`(player.isListeningMode).thenReturn(false)
        `when`(player.isAudioOnly).thenReturn(false)
        assertEquals(video, WidgetPlayback.read(player, true))
    }

    @Test
    fun `controls reuse the active player`() {
        WidgetCommand.PREVIOUS.dispatch(player)
        WidgetCommand.TOGGLE.dispatch(player)
        WidgetCommand.NEXT.dispatch(player)
        WidgetCommand.STOP.dispatch(player)
        verify(player).playPrevious()
        verify(player).playPause()
        verify(player).playNext()
        verify(player).onPlaybackShutdown()
    }

    @Test
    fun `stale buttons do nothing after a session stops`() {
        `when`(engine.playbackState).thenReturn(Engine.STATE_IDLE)
        WidgetCommand.entries.forEach { it.dispatch(player) }
        verify(player, never()).playPrevious()
        verify(player, never()).playPause()
        verify(player, never()).playNext()
        verify(player, never()).onPlaybackShutdown()
    }

    @Test
    fun `skip checks the end of the offline queue again at click time`() {
        `when`(queue.index).thenReturn(2)
        `when`(queue.isOfflineOnly).thenReturn(true)
        WidgetCommand.NEXT.dispatch(player)
        verify(player, never()).playNext()
    }

    @Test
    fun `a second copy of the same URL must first synchronize its item and index`() {
        `when`(queue.index).thenReturn(1)
        assertNull(WidgetPlayback.read(player, true)?.artwork)
        `when`(engine.currentMediaItemIndex).thenReturn(1)
        `when`(player.currentItem).thenReturn(mock(PlayQueueItem::class.java))
        assertNull(WidgetPlayback.read(player, true)?.artwork)
        `when`(player.currentItem).thenReturn(item)
        assertSame(art, WidgetPlayback.read(player, true)?.artwork)
    }
}
