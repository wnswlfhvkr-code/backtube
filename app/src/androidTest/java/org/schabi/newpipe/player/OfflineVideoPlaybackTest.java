package org.schabi.newpipe.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.callOnMain;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.runOnMain;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.waitFor;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import androidx.appcompat.widget.Toolbar;
import androidx.core.content.ContextCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import com.google.android.exoplayer2.C;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.PlayerBinding;
import org.schabi.newpipe.offline.OfflineLibrary;
import org.schabi.newpipe.offline.OfflineLibraryActivity;
import org.schabi.newpipe.offline.OfflineStore;
import org.schabi.newpipe.offline.OfflineThumbnailFiles;
import org.schabi.newpipe.player.SavedPlaybackTestSupport.RejectNetwork;
import org.schabi.newpipe.player.helper.PlayerHelper;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.player.ui.MainPlayerUi;
import org.schabi.newpipe.player.ui.PopupPlayerUi;
import org.schabi.newpipe.player.ui.VideoPlayerUi;
import org.schabi.newpipe.util.DataSaver;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.NavigationHelper;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Owned generated media, real MAIN surface and decoder counters, no extractor network allowed. */
@RunWith(AndroidJUnit4.class)
public class OfflineVideoPlaybackTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final CountDownLatch connected = new CountDownLatch(1);
    private final List<String> created = new ArrayList<>();
    private OfflineLibrary library;
    private PlayerService service;
    private Player player;
    private boolean bound;
    private Boolean previousAutoQueue;
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(final ComponentName name, final IBinder binder) {
            service = ((PlayerService.LocalBinder) binder).getService();
            connected.countDown();
        }
        @Override public void onServiceDisconnected(final ComponentName name) {
            service = null;
        }
    };

    @Before public void setUp() throws Exception {
        library = OfflineLibrary.get(context);
        ContextCompat.startForegroundService(context, new Intent(context, PlayerService.class)
                .putExtra(PlayerService.SHOULD_START_FOREGROUND_EXTRA, true));
        bound = context.bindService(new Intent(context, PlayerService.class)
                .setAction(PlayerService.BIND_PLAYER_HOLDER_ACTION), connection,
                Context.BIND_AUTO_CREATE);
        assertTrue(bound);
        assertTrue(connected.await(30, TimeUnit.SECONDS));
        assertTrue(waitFor(() -> callOnMain(() -> service.getPlayer() != null), 30));
        player = callOnMain(service::getPlayer);
        final String key = context.getString(R.string.auto_queue_key);
        if (player.getPrefs().contains(key)) {
            previousAutoQueue = player.getPrefs().getBoolean(key, false);
        }
        runOnMain(() -> player.setAutoQueueEnabled(false));
    }

    @After public void tearDown() throws Exception {
        runOnMain(() -> {
            for (final Stage stage : Stage.values()) {
                if (stage == Stage.PRE_ON_CREATE || stage == Stage.DESTROYED) {
                    continue;
                }
                for (final android.app.Activity activity : new ArrayList<>(
                        ActivityLifecycleMonitorRegistry.getInstance()
                                .getActivitiesInStage(stage))) {
                    if (activity instanceof MainActivity || activity instanceof PlayQueueActivity
                            || activity instanceof OfflineLibraryActivity) {
                        activity.finish();
                    }
                }
            }
            if (service != null) {
                service.destroyPlayerAndStopService();
            }
        });
        if (bound) {
            context.unbindService(connection);
        }
        if (player != null) {
            final String key = context.getString(R.string.auto_queue_key);
            final SharedPreferences.Editor editor = player.getPrefs().edit();
            if (previousAutoQueue == null) {
                editor.remove(key);
            } else {
                editor.putBoolean(key, previousAutoQueue);
            }
            editor.apply();
        }
        for (final String id : created) {
            library.store().delete(id);
        }
        // A delayed SystemUI dismissal can otherwise stop the next test's media session.
        SavedPlaybackTestSupport.awaitPlaybackTeardown(context);
    }

    @Test
    public void singleSavedVideoRendersFramesAndAudioWithoutNetwork() throws Exception {
        final OfflineStore.Entry video = save(true);
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueue queue = library.queue(video);
            runOnMain(() -> NavigationHelper.playOnMainPlayer(context, queue, false));
            assertRenderedVideo(video.localUrl());
            assertTrue("saved artwork did not reach the active player", waitFor(
                    () -> callOnMain(() -> player.getThumbnail() != null
                            && player.getCurrentStreamInfo().map(info ->
                                    !info.getThumbnails().isEmpty()
                                    && info.getThumbnails().get(0).getUrl().startsWith("file:"))
                                    .orElse(false)), 30));
            runOnMain(() -> {
                player.pause();
                player.getExoPlayer().seekTo(1000);
                player.getAudioReactor().setPlaybackGain(.6f);
                player.setSleepTimer(60_000);
            });
            final Object engine = callOnMain(player::getExoPlayer);
            final Object activeQueue = callOnMain(player::getPlayQueue);
            runOnMain(() -> player.setListeningMode(true));
            assertTrue(waitFor(() -> callOnMain(() -> !player.getExoPlayer()
                    .getCurrentTracks().isTypeSelected(C.TRACK_TYPE_VIDEO)), 30));
            runOnMain(() -> player.setListeningMode(false));
            assertTrue(waitFor(() -> callOnMain(() -> player.getExoPlayer()
                    .getCurrentTracks().isTypeSelected(C.TRACK_TYPE_VIDEO)), 30));
            runOnMain(() -> {
                assertSame(engine, player.getExoPlayer());
                assertSame(activeQueue, player.getPlayQueue());
                assertFalse(player.getPlayWhenReady());
                assertEquals(1000, player.getExoPlayer().getCurrentPosition(), 300);
                assertEquals(.6f, player.getExoPlayer().getVolume(), .001f);
                assertTrue(player.getSleepTimerRemainingMillis() > 0);
            });
            runOnMain(() -> {
                player.continueInBackgroundOnUiExit();
                assertEquals(PlayerType.AUDIO, player.getPlayerType());
                context.startActivity(new Intent(context, PlayQueueActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            });
            assertTrue(waitFor(() -> callOnMain(() ->
                    SavedPlaybackTestSupport.controllerReady(player)), 30));
            runOnMain(() -> assertTrue(SavedPlaybackTestSupport.activeQueueActivity()
                    .findViewById(R.id.metadata).performAccessibilityAction(
                            AccessibilityNodeInfo.ACTION_EXPAND, null)));
            assertTrue("paused saved video did not reopen MAIN", waitFor(() -> callOnMain(() ->
                    player.getPlayerType() == PlayerType.MAIN
                            && player.UIs().get(MainPlayerUi.class).map(ui ->
                                    ui.getBinding().surfaceView.isShown()
                                            && ui.getBinding().surfaceView.getHolder()
                                                    .getSurface().isValid()).orElse(false)
                            && player.getExoPlayer().getCurrentTracks()
                                    .isTypeSelected(C.TRACK_TYPE_VIDEO)), 30));
            final PlayerBinding reopened = callOnMain(() -> player.UIs()
                    .get(MainPlayerUi.class).orElseThrow().getBinding());
            assertEquals(video.title,
                    callOnMain(() -> reopened.titleTextView.getText().toString()));
            assertEquals(View.GONE, (int) callOnMain(reopened.qualityTextView::getVisibility));
            assertEquals(1000, callOnMain(reopened.playbackSeekBar::getProgress), 300);
            runOnMain(() -> {
                assertFalse(player.getPlayWhenReady());
                assertEquals(1000, player.getExoPlayer().getCurrentPosition(), 300);
                assertEquals(.6f, player.getExoPlayer().getVolume(), .001f);
            });
            assertEquals(0, network.requests.get());
        }
    }

    @Test
    public void playingSavedVideoKeepsRenderingInPopupAfterScreenShrinks() throws Exception {
        final PlayQueue queue = library.queue(save(true, "listening-mode-fixture"));
        final SharedPreferences prefs = player.getPrefs();
        final String width = context.getString(R.string.popup_saved_width_key);
        final boolean hadWidth = prefs.contains(width);
        final float previousWidth = prefs.getFloat(width, 0);
        try (RejectNetwork network = new RejectNetwork()) {
            prefs.edit().putFloat(width, 10_000f).apply();
            PlaybackTestUi.withPopupPermission(context, player, () -> {
                runOnMain(() -> NavigationHelper.playOnMainPlayer(context, queue, false));
                assertRenderedVideo(queue.getItem().getUrl());
                final Object engine = callOnMain(player::getExoPlayer);
                final View popup = detailPopup();
                assertTrue(callOnMain(popup::performClick));
                assertTrue("playing popup did not attach", waitFor(() -> callOnMain(() ->
                        player.UIs().get(PopupPlayerUi.class).map(ui ->
                                ui.getBinding().surfaceView.isShown()
                                        && ui.getBinding().surfaceView.getHolder().getSurface()
                                        .isValid() && player.isPlaying()).orElse(false)), 30));
                final PopupPlayerUi ui = callOnMain(() ->
                        player.UIs().get(PopupPlayerUi.class).orElseThrow());
                assertTrue(callOnMain(() -> ui.getPopupLayoutParams().width <= ui.getScreenWidth()
                        && ui.getPopupLayoutParams().height <= ui.getScreenHeight()));
                final long start = callOnMain(() -> player.getExoPlayer().getCurrentPosition());
                final int rendered = callOnMain(() -> player.getExoPlayer()
                        .getVideoDecoderCounters().renderedOutputBufferCount);
                assertTrue("saved popup did not advance", waitFor(() -> callOnMain(() ->
                        player.getExoPlayer().getCurrentPosition() > start + 300
                                && player.getExoPlayer().getVideoDecoderCounters() != null
                                && player.getExoPlayer().getVideoDecoderCounters()
                                .renderedOutputBufferCount > rendered), 15));
                assertSame(engine, callOnMain(player::getExoPlayer));
                assertTrue(callOnMain(player::getPlayWhenReady));
            });
            assertEquals(0, network.requests.get());
        } finally {
            final SharedPreferences.Editor editor = prefs.edit();
            (hadWidth ? editor.putFloat(width, previousWidth) : editor.remove(width)).apply();
        }
    }

    private View detailPopup() throws Exception {
        final View popup = callOnMain(() -> player.UIs().get(MainPlayerUi.class)
                .orElseThrow().getParentActivity().orElseThrow()
                .findViewById(R.id.detail_controls_popup));
        assertTrue("popup action must be visible for a saved queue", waitFor(() ->
                callOnMain(() -> popup.isShown() && popup.isEnabled()
                        && popup.getGlobalVisibleRect(new Rect())), 5));
        return popup;
    }

    @Test
    public void audioFirstSavedQueueOffersPopupBeforeTheFirstVideo() throws Exception {
        final OfflineStore.Entry audio = save(false);
        final OfflineStore.Entry video = save(true);
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueue queue = library.queueSelected(List.of(audio.id, video.id));
            runOnMain(() -> NavigationHelper.playOnMainPlayer(context, queue, false));
            assertTrue(waitFor(() -> callOnMain(() -> player.isPlaying()
                    && audio.localUrl().equals(player.getVideoUrl())), 30));
            runOnMain(player::pause);
            final View popup = detailPopup();
            PlaybackTestUi.withPopupPermission(context, player, () -> {
                assertTrue(callOnMain(popup::performClick));
                assertTrue(waitFor(() -> callOnMain(() -> player.popupPlayerSelected()
                        && player.UIs().get(PopupPlayerUi.class).map(ui ->
                        ui.getBinding().endScreen.isShown()).orElse(false)), 30));
                assertEquals(audio.localUrl(), callOnMain(player::getVideoUrl));
                assertFalse(callOnMain(player::getPlayWhenReady));
                runOnMain(() -> {
                    player.playNext();
                    player.play();
                });
                assertTrue("next saved video did not render in the same popup",
                        waitFor(() -> callOnMain(() -> player.popupPlayerSelected()
                                && video.localUrl().equals(player.getVideoUrl())
                                && player.getExoPlayer().getVideoDecoderCounters() != null
                                && player.getExoPlayer().getVideoDecoderCounters()
                                .renderedOutputBufferCount > 0), 30));
                assertFalse("previous audio label covers the video", callOnMain(() ->
                        player.UIs().get(PopupPlayerUi.class).orElseThrow()
                                .getBinding().popupAudioCover.isShown()));
            });
            assertEquals(0, network.requests.get());
        }
    }

    @Test
    public void savedVideoPopupRoundTripKeepsPausedQueueAndPosition() throws Exception {
        final OfflineStore.Entry audio = save(false);
        final OfflineStore.Entry video = save(true);
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueue queue = library.queueSelected(List.of(audio.id, video.id));
            queue.setIndex(1);
            runOnMain(() -> NavigationHelper.playOnMainPlayer(context, queue, false));
            assertRenderedVideo(video.localUrl());
            runOnMain(() -> {
                player.pause();
                player.getExoPlayer().seekTo(1000);
                player.getAudioReactor().setPlaybackGain(.6f);
                player.setSleepTimer(300_000);
            });
            final Object engine = callOnMain(player::getExoPlayer);
            final PlayQueue active = callOnMain(player::getPlayQueue);
            final var activity = callOnMain(() -> player.UIs().get(MainPlayerUi.class)
                    .orElseThrow().getParentActivity().orElseThrow());
            final View popup = detailPopup();
            captureIfRequested("offline-video-detail.png");
            PlaybackTestUi.withPopupPermission(context, player, () -> {
                assertTrue(callOnMain(popup::performClick));
                assertPausedVideo(PopupPlayerUi.class, active, engine);
                final PopupPlayerUi ui = callOnMain(() ->
                        player.UIs().get(PopupPlayerUi.class).orElseThrow());
                assertPopupControls(ui);
                assertSmallPopupSeek(ui);
                final TextView detailTime = activity.findViewById(R.id.detail_position_view);
                for (final int second : new int[]{2, 1}) {
                    runOnMain(() -> player.seekTo(second * 1000L));
                    final String expected = Localization.getDurationString(second);
                    assertTrue("paused seek should update the popup and the detail thumbnail",
                            waitFor(() -> callOnMain(() -> !player.getPlayWhenReady()
                                    && detailTime.isShown()
                                    && expected.contentEquals(detailTime.getText())
                                    && expected.contentEquals(ui.getBinding().playbackCurrentTime
                                            .getText())), 10));
                }
                // The time label moves before the decoder finishes seeking. The final onPaused
                // callback shows controls again and would otherwise race the drag below.
                assertTrue("popup did not finish the paused seek", waitFor(() -> callOnMain(() ->
                        player.getCurrentState() == Player.STATE_PAUSED
                                && !player.getPlayWhenReady()
                                && ui.getBinding().loadingPanel.getVisibility() == View.GONE), 10));
                assertCancelledDrag(ui);
                runOnMain(activity::recreate);
                assertTrue("host did not recreate under the popup", waitFor(() -> callOnMain(() ->
                        ActivityLifecycleMonitorRegistry.getInstance()
                                .getActivitiesInStage(Stage.RESUMED).stream()
                                .anyMatch(a -> a instanceof MainActivity && a != activity
                                        && a.findViewById(R.id.detail_controls_popup) != null)),
                        30));
                assertPausedVideo(PopupPlayerUi.class, active, engine);
                assertTrue(callOnMain(ui.getBinding().fullScreenButton::performClick));
                assertPausedVideo(MainPlayerUi.class, active, engine);
                captureIfRequested("offline-video-expanded.png");
            });
            assertEquals(0, network.requests.get());
        }
    }

    private void captureIfRequested(final String name) throws Exception {
        if (Boolean.parseBoolean(InstrumentationRegistry.getArguments()
                .getString("captureOfflinePlayback"))) {
            PlaybackTestUi.captureScreen(context, name);
        }
    }

    private void assertPopupControls(final PopupPlayerUi ui) throws Exception {
        final PlayerBinding binding = ui.getBinding();
        runOnMain(() -> ui.showControls(0));
        assertTrue("popup primary controls are clipped", waitFor(() -> callOnMain(() ->
                binding.listeningMode.getGlobalVisibleRect(new Rect())
                        && binding.fullScreenButton.getGlobalVisibleRect(new Rect())), 5));
        captureIfRequested("offline-video-popup.png");
        runOnMain(() -> binding.primaryControlsScroll.fullScroll(View.FOCUS_RIGHT));
        assertTrue("popup speed control is clipped", waitFor(() -> callOnMain(() ->
                binding.playbackSpeed.getGlobalVisibleRect(new Rect())), 5));
        PlaybackTestUi.tapCenter(binding.playbackSpeed);
        final String speed = PlayerHelper.formatSpeed(1.25);
        assertTrue("empty popup speed menu", waitFor(() -> visibleAction(speed), 5));
        captureIfRequested("offline-popup-speed.png");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
    }

    private void assertSmallPopupSeek(final PopupPlayerUi ui) throws Exception {
        final PlayerBinding binding = ui.getBinding();
        final int originalWidth = callOnMain(() -> ui.getPopupLayoutParams().width);
        final int minimum = context.getResources().getDimensionPixelSize(
                R.dimen.popup_minimum_width);
        try {
            runOnMain(() -> {
                ui.changePopupSize(minimum);
                // Start away from the center. With this short fixture, a tap at 50% while
                // at 1s can fall inside the thumb, which Android treats as a grab in place.
                player.seekTo(0);
                ui.showControls(0);
            });
            assertTrue("small popup did not settle", waitFor(() -> callOnMain(() ->
                    binding.getRoot().getWidth() == minimum && binding.playbackSeekBar.isShown()
                            && binding.playbackSeekBar.isEnabled()
                            && binding.playbackSeekBar.getMax() > 2000
                            && binding.playbackSeekBar.getProgress() == 0
                            && player.getCurrentState() == Player.STATE_PAUSED), 10));
            // A real tap must reach the track, even directly below the large play button.
            PlaybackTestUi.tapCenter(binding.playbackSeekBar);
            assertTrue("tapping the middle of the small popup must seek without resuming",
                    waitFor(() -> callOnMain(() -> {
                        final long target = binding.playbackSeekBar.getMax() / 2;
                        final long position = player.getExoPlayer().getCurrentPosition();
                        return !player.getPlayWhenReady()
                                && player.getCurrentState() == Player.STATE_PAUSED
                                && Math.abs(position - target) < 180;
                    }), 10));
            captureIfRequested("offline-popup-small-seek.png");
        } finally {
            runOnMain(() -> ui.changePopupSize(originalWidth));
        }
    }

    private void assertCancelledDrag(final PopupPlayerUi ui) throws Exception {
        runOnMain(() -> ui.hideControls(0, 0));
        assertTrue("controls still visible before dragging the popup",
                waitFor(() -> callOnMain(() -> !ui.isControlsVisible()), 5));
        runOnMain(() -> {
            final var params = ui.getPopupLayoutParams();
            final int y = params.y;
            final int dy = y < (ui.getScreenHeight() - params.height) / 2 ? 48 : -48;
            PlaybackTestUi.swipe(ui.getBinding().getRoot(), 0, dy, true);
            assertTrue("popup did not move", params.y != y);
        });
        assertTrue("cancelled drag left the close target on screen", waitFor(() -> callOnMain(
                () -> !ui.getCloseOverlayBinding().closeButton.isShown()), 5));
        assertFalse(callOnMain(ui::isPopupClosing));
        runOnMain(() -> ui.showControls(0));
    }

    private void assertPausedVideo(final Class<? extends VideoPlayerUi> type,
                                   final PlayQueue queue, final Object engine) throws Exception {
        assertTrue("missing video surface for " + type.getSimpleName(), waitFor(() ->
                callOnMain(() -> player.UIs().get(type).map(ui ->
                        ui.getBinding().surfaceView.isShown()
                                && ui.getBinding().surfaceView.getHolder().getSurface().isValid()
                                && player.getExoPlayer().getCurrentTracks()
                                        .isTypeSelected(C.TRACK_TYPE_VIDEO)).orElse(false)), 30));
        assertSame(engine, callOnMain(player::getExoPlayer));
        assertSame(queue, callOnMain(player::getPlayQueue));
        assertEquals(2, queue.size());
        assertEquals(1, queue.getIndex());
        assertFalse(callOnMain(player::getPlayWhenReady));
        assertEquals(1000, callOnMain(() -> player.getExoPlayer().getCurrentPosition()), 300);
        assertEquals(.6f, callOnMain(() -> player.getExoPlayer().getVolume()), .001f);
        assertTrue(callOnMain(() -> player.getSleepTimerRemainingMillis() > 0));
        final PlayerBinding binding = callOnMain(() -> player.UIs().get(type)
                .orElseThrow().getBinding());
        assertEquals(View.GONE, (int) callOnMain(binding.share::getVisibility));
        assertEquals(View.GONE, (int) callOnMain(binding.openInBrowser::getVisibility));
    }

    @Test
    public void historyOffersPopupForSavedAudioAndKeepsRemovedRowsEditable() throws Exception {
        exerciseSavedListMenu(true);
    }

    @Test
    public void playlistPopupKeepsOrderWhileSkippingRemovedSaves() throws Exception {
        exerciseSavedListMenu(false);
    }

    private void exerciseSavedListMenu(final boolean history) throws Exception {
        final OfflineStore.Entry removed = save(false);
        final OfflineStore.Entry selected = save(false);
        final OfflineStore.Entry next = save(false);
        final String source = history ? "history" : "playlist";
        try (RejectNetwork network = new RejectNetwork();
             SavedListFixture list = new SavedListFixture(context)) {
            list.open(library, List.of(removed, selected, next), history);
            list.openMenu(0, R.string.offline_unavailable);
            assertTrue(waitFor(() -> visibleAction(R.string.delete), 15));
            assertTrue(visibleAction(R.string.offline_open_list));
            assertFalse(visibleAction(R.string.start_here_on_popup));
            assertFalse(visibleAction(R.string.share));
            assertFalse(visibleAction(R.string.download));
            assertFalse(visibleAction(R.string.set_as_playlist_thumbnail));
            captureIfRequested("offline-" + source + "-unavailable.png");
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    && !Settings.canDrawOverlays(context)) {
                cancelPopupPermission(list, source);
            }
            PlaybackTestUi.withPopupPermission(context, player, () -> {
                list.openMenu(1, R.string.offline_saved_file);
                assertTrue(waitFor(() -> visibleAction(R.string.start_here_on_popup), 15));
                assertTrue(visibleAction(R.string.start_here_on_background));
                assertFalse(visibleAction(R.string.share));
                assertFalse(visibleAction(R.string.open_in_browser));
                assertFalse(visibleAction(R.string.download));
                captureIfRequested("offline-" + source + "-popup-menu.png");
                PlaybackTestUi.clickAccessibilityText(context.getString(
                        R.string.start_here_on_popup));
                assertTrue("saved popup did not play from " + source, waitFor(() ->
                        callOnMain(() -> player.popupPlayerSelected() && player.isPlaying()
                                && selected.localUrl().equals(player.getVideoUrl())
                                && player.UIs().get(PopupPlayerUi.class).isPresent()), 45));
                final PlayQueue queue = callOnMain(player::getPlayQueue);
                assertEquals(history ? 1 : 2, queue.size());
                assertTrue(queue.isOfflineOnly());
                if (!history) {
                    assertEquals(next.localUrl(), queue.getItem(1).getUrl());
                }
            });
            assertEquals(0, network.requests.get());
        }
    }

    private void cancelPopupPermission(final SavedListFixture list, final String source)
            throws Exception {
        list.openMenu(1, R.string.offline_saved_file);
        assertTrue(waitFor(() -> visibleAction(R.string.start_here_on_popup), 15));
        PlaybackTestUi.clickAccessibilityText(context.getString(R.string.start_here_on_popup));
        assertTrue(waitFor(() -> visibleAction(R.string.permission_display_over_apps)
                && visibleAction(R.string.settings) && visibleAction(android.R.string.cancel), 15));
        captureIfRequested("offline-" + source + "-permission.png");
        PlaybackTestUi.clickAccessibilityText(context.getString(android.R.string.cancel));
        assertTrue(waitFor(() -> !visibleAction(R.string.permission_display_over_apps), 15));
        assertFalse(Settings.canDrawOverlays(context));
        assertFalse(callOnMain(player::popupPlayerSelected));
    }

    @Test
    public void shelfSelectionSurvivesRotationAndOpensPopupInShelfOrder() throws Exception {
        final var first = save(false, "", "", "Audio A");
        save(true, "offline-generated-av", "", "Video B");
        final var last = save(false, "", "", "Audio C");
        try (RejectNetwork network = new RejectNetwork()) {
            final var shelf = (OfflineLibraryActivity) InstrumentationRegistry.getInstrumentation()
                    .startActivitySync(new Intent(context, OfflineLibraryActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            assertTrue("selection unavailable", waitFor(() -> callOnMain(() ->
                    shelf.hasWindowFocus() && shelf.findViewById(R.id.offline_select).isEnabled()
                            && shelf.findViewById(R.id.offline_select).performClick()), 30));
            selectShelfItem(shelf, last, R.id.offline_item_check);
            selectShelfItem(shelf, first, R.id.itemRoot);
            assertTrue("two selected rows", waitFor(() ->
                    callOnMain(() -> twoSelected(shelf)), 10));
            captureIfRequested("offline-shelf-selected.png");
            runOnMain(() -> shelf.setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
            assertTrue("selection lost after rotation", waitFor(() -> callOnMain(() -> {
                final var current = resumedShelf();
                return current != null && current.getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_LANDSCAPE && twoSelected(current);
            }), 30));
            captureIfRequested("offline-shelf-selected-landscape.png");
            assertTrue(callOnMain(() -> resumedShelf().findViewById(R.id.offline_play_selected)
                    .performClick()));
            assertTrue("selection did not start with the first shelf row", waitFor(() ->
                    callOnMain(() -> player.isPlaying()
                            && first.localUrl().equals(player.getVideoUrl())), 30));
            runOnMain(player::pause);
            final var queue = callOnMain(player::getPlayQueue);
            assertEquals(2, queue.size());
            assertEquals(last.localUrl(), queue.getItem(1).getUrl());
            assertTrue("popup missing from selected queue", waitFor(() -> callOnMain(() ->
                    SavedPlaybackTestSupport.controllerReady(player)
                            && popupButtonVisible(SavedPlaybackTestSupport.activeQueueActivity())),
                    30));
            PlaybackTestUi.withPopupPermission(context, player, () -> {
                assertTrue(callOnMain(() -> SavedPlaybackTestSupport.activeQueueActivity()
                        .findViewById(R.id.action_switch_popup).performClick()));
                assertTrue(waitFor(() -> callOnMain(() -> player.popupPlayerSelected()
                        && player.UIs().get(PopupPlayerUi.class).map(ui ->
                        ui.getBinding().endScreen.isShown()).orElse(false)), 30));
                assertSame(queue, callOnMain(player::getPlayQueue));
                assertFalse(callOnMain(player::getPlayWhenReady));
                assertEquals(0, queue.getIndex());
                assertEquals(first.localUrl(), queue.getItem().getUrl());
            });
            assertEquals(0, network.requests.get());
        }
    }

    private void selectShelfItem(final OfflineLibraryActivity shelf,
                                 final OfflineStore.Entry entry, final int target)
            throws Exception {
        assertTrue("select " + entry.title, waitFor(() -> callOnMain(() -> {
            final View row = shelf.findViewById(R.id.offline_saved_rows).findViewWithTag(entry.id);
            return row != null && row.findViewById(R.id.offline_item_check).isShown()
                    && row.findViewById(target).getGlobalVisibleRect(new Rect())
                    && row.findViewById(target).performClick();
        }), 10));
    }

    private boolean twoSelected(final OfflineLibraryActivity shelf) {
        final View play = shelf.findViewById(R.id.offline_play_selected);
        final Rect visible = new Rect();
        final TextView label = shelf.findViewById(R.id.offline_selected_count);
        return shelf.hasWindowFocus() && play.isEnabled() && play.getGlobalVisibleRect(visible)
                && visible.height() == play.getHeight()
                && shelf.getString(R.string.offline_selected_count, 2)
                        .contentEquals(label.getText());
    }

    private OfflineLibraryActivity resumedShelf() {
        return ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .stream().filter(OfflineLibraryActivity.class::isInstance)
                .map(OfflineLibraryActivity.class::cast).findFirst().orElse(null);
    }

    @Test
    public void shelfOverflowStartsSavedVideoInPopupWithoutOpeningDetails() throws Exception {
        final OfflineStore.Entry video = save(true, "listening-mode-fixture");
        try (RejectNetwork network = new RejectNetwork()) {
            PlaybackTestUi.withPopupPermission(context, player, () -> {
                openShelfPopup(video, false);
                assertTrue("no video surface after opening from the shelf", waitFor(() ->
                        callOnMain(() -> player.popupPlayerSelected() && player.isPlaying()
                                && video.localUrl().equals(player.getVideoUrl())
                                && player.UIs().get(PopupPlayerUi.class).map(ui ->
                                ui.getBinding().surfaceView.isShown()).orElse(false)
                                && player.getExoPlayer().getVideoDecoderCounters() != null
                                && player.getExoPlayer().getVideoDecoderCounters()
                                .renderedOutputBufferCount > 0), 60));
                assertEquals(1, (int) callOnMain(() -> player.getPlayQueue().size()));
                assertTrue(callOnMain(() -> player.UIs().get(MainPlayerUi.class).isEmpty()));
                captureIfRequested("offline-shelf-popup-playing.png");
            });
            assertEquals(0, network.requests.get());
        }
    }

    @Test
    public void shelfPopupOnCurrentAudioKeepsPausedQueueAndSeek() throws Exception {
        final OfflineStore.Entry audio = save(false);
        final OfflineStore.Entry next = save(false);
        addGeneratedCover(audio);
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueue queue = library.queueSelected(List.of(audio.id, next.id));
            runOnMain(() -> NavigationHelper.playOnBackgroundPlayer(context, queue, true));
            assertTrue(waitFor(() -> callOnMain(() -> player.isPlaying()
                    && audio.localUrl().equals(player.getVideoUrl())), 30));
            runOnMain(() -> {
                player.pause();
                player.getExoPlayer().seekTo(1000);
            });
            final Object engine = callOnMain(player::getExoPlayer);
            final PlayQueue active = callOnMain(player::getPlayQueue);
            PlaybackTestUi.withPopupPermission(context, player, () -> {
                openShelfPopup(audio, true);
                assertTrue("audio popup not shown", waitFor(() -> callOnMain(() ->
                        player.popupPlayerSelected() && player.UIs().get(PopupPlayerUi.class)
                                .map(ui -> ui.getBinding().endScreen.isShown())
                                .orElse(false)), 30));
                assertTrue("saved audio art is missing or covered", waitFor(() ->
                        callOnMain(() -> player.UIs().get(PopupPlayerUi.class)
                                .map(ui -> ui.getBinding().endScreen.getDrawable() != null
                                        && !ui.getBinding().popupAudioCover.isShown())
                                .orElse(false)), 15));
                assertSame(engine, callOnMain(player::getExoPlayer));
                assertSame(active, callOnMain(player::getPlayQueue));
                assertEquals(next.localUrl(), active.getItem(1).getUrl());
                assertFalse(callOnMain(player::getPlayWhenReady));
                assertEquals(1000L, (long) callOnMain(() ->
                        player.getExoPlayer().getCurrentPosition()), 100L);
            });
            assertEquals(0, network.requests.get());
        }
    }

    private void addGeneratedCover(final OfflineStore.Entry entry) throws Exception {
        final var directory = OfflineThumbnailFiles.directory(library.store(), entry);
        assertTrue(directory.isDirectory() || directory.mkdirs());
        final var file = OfflineThumbnailFiles.file(library.store(), entry);
        final Bitmap cover = Bitmap.createBitmap(80, 45, Bitmap.Config.ARGB_8888);
        try (FileOutputStream output = new FileOutputStream(file)) {
            cover.eraseColor(android.graphics.Color.BLUE);
            assertTrue(cover.compress(Bitmap.CompressFormat.JPEG, 90, output));
        } finally {
            cover.recycle();
        }
    }

    private void openShelfPopup(final OfflineStore.Entry entry, final boolean current)
            throws Exception {
        final var shelf = InstrumentationRegistry.getInstrumentation().startActivitySync(
                new Intent(context, OfflineLibraryActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        assertTrue("saved item menu unavailable", waitFor(() -> callOnMain(() -> {
            final View row = shelf.findViewById(R.id.offline_saved_rows)
                    .findViewWithTag(entry.id);
            return row != null && shelf.hasWindowFocus()
                    && (!current || row.findViewById(R.id.itemRoot).isSelected())
                    && row.findViewById(R.id.offline_item_menu).performClick();
        }), 30));
        assertTrue("the shelf did not offer a popup", waitFor(() ->
                visibleAction(R.string.popup_player), 10));
        if (!current) {
            captureIfRequested("offline-shelf-popup-menu.png");
        }
        PlaybackTestUi.clickAccessibilityText(context.getString(R.string.popup_player));
    }

    @Test
    public void openingSavedVideoFromShelfKeepsWebActionsOnTheOriginalPage() throws Exception {
        final String original = "https://example.invalid/watch?v=generated";
        final OfflineStore.Entry entry = save(true, "offline-generated-av", original);
        try (RejectNetwork network = new RejectNetwork()) {
            final var shelf = InstrumentationRegistry.getInstrumentation().startActivitySync(
                    new Intent(context, OfflineLibraryActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            assertTrue("saved row was not playable", waitFor(() -> callOnMain(() -> {
                final View row = shelf.findViewById(R.id.offline_saved_rows)
                        .findViewWithTag(entry.id);
                return row != null && row.findViewById(R.id.itemRoot).isEnabled()
                        && row.findViewById(R.id.itemRoot).performClick();
            }), 30));
            assertRenderedVideo(entry.localUrl());
            runOnMain(player::pause);
            detailPopup();
            final var activity = callOnMain(() -> player.UIs().get(MainPlayerUi.class)
                    .orElseThrow().getParentActivity().orElseThrow());
            assertTrue(callOnMain(() -> activity.findViewById(R.id.detail_title_root_layout)
                    .performClick()));
            for (final int id : new int[]{R.id.detail_controls_share,
                    R.id.detail_controls_open_in_browser, R.id.share, R.id.openInBrowser}) {
                assertEquals(context.getResources().getResourceEntryName(id), View.VISIBLE,
                        (int) callOnMain(() -> activity.findViewById(id).getVisibility()));
            }
            assertEquals(View.VISIBLE, (int) callOnMain(() -> activity
                    .findViewById(R.id.detail_secondary_control_panel).getVisibility()));
            assertTrue(callOnMain(player::getVideoUrlAtCurrentTime).startsWith(original + "&t="));
            assertEquals(entry.localUrl(), callOnMain(player::getVideoUrl));
            captureIfRequested("offline-original-actions.png");
            assertEquals(0, network.requests.get());
        }
    }

    @Test
    public void savedDetailsKeepLocalActionsAndSkipOnlineLinks() throws Exception {
        final PlayQueue queue = library.queue(save(true));
        try (RejectNetwork network = new RejectNetwork()) {
            runOnMain(() -> NavigationHelper.playOnMainPlayer(context, queue, false));
            assertRenderedVideo(queue.getItem().getUrl());
            runOnMain(player::pause);
            final MainPlayerUi ui = callOnMain(() ->
                    player.UIs().get(MainPlayerUi.class).orElseThrow());
            final var activity = callOnMain(() -> ui.getParentActivity().orElseThrow());
            final View popup = detailPopup();
            runOnMain(() -> {
                for (final int id : new int[]{R.id.detail_controls_sleep_timer,
                        R.id.detail_controls_playlist_append}) {
                    final TextView action = activity.findViewById(id);
                    assertTrue(action.isShown());
                    assertEquals("wrapped labels should keep the first line aligned",
                            popup.getTop() + popup.getBaseline(),
                            action.getTop() + action.getBaseline());
                    assertTrue("all lines of the label must fit", action.getLayout().getHeight()
                            <= action.getHeight() - action.getCompoundPaddingTop()
                            - action.getCompoundPaddingBottom());
                }
            });
            for (final int id : new int[]{R.id.detail_controls_share,
                    R.id.detail_controls_open_in_browser, R.id.detail_controls_play_with_kodi,
                    R.id.detail_controls_download, R.id.detail_controls_offline_save,
                    R.id.details_panel, R.id.share, R.id.openInBrowser, R.id.playWithKodi}) {
                assertEquals(context.getResources().getResourceEntryName(id), View.GONE,
                        (int) callOnMain(() -> activity.findViewById(id).getVisibility()));
            }
            assertFalse(callOnMain(() -> activity.findViewById(R.id.detail_uploader_root_layout)
                    .isClickable()));
            final View title = callOnMain(() ->
                    activity.findViewById(R.id.detail_title_root_layout));
            assertTrue(callOnMain(title::performClick));
            assertEquals(10, (int) callOnMain(() -> activity
                    .<TextView>findViewById(R.id.detail_video_title_view).getMaxLines()));
            assertEquals(View.GONE, (int) callOnMain(() -> activity
                    .findViewById(R.id.detail_secondary_control_panel).getVisibility()));
            assertTrue(callOnMain(title::performClick));
            assertEquals(1, (int) callOnMain(() -> activity
                    .<TextView>findViewById(R.id.detail_video_title_view).getMaxLines()));
            assertEquals(activity.getString(R.string.offline_video_copy), callOnMain(() ->
                    activity.<TextView>findViewById(R.id.detail_sub_channel_text_view)
                            .getText().toString()));
            assertEquals(0, network.requests.get());
        }
    }

    @Test
    public void savedControllerPreservesOnlineTabAndOmitsStreamingSettings() throws Exception {
        final SharedPreferences prefs = player.getPrefs();
        final String key = context.getString(R.string.stream_info_selected_tab_key);
        final String previous = prefs.getString(key, null);
        final PlayQueue queue = library.queue(save(true));
        try (RejectNetwork network = new RejectNetwork()) {
            prefs.edit().putString(key, "COMMENTS").apply();
            runOnMain(() -> NavigationHelper.playOnMainPlayer(context, queue, false));
            assertRenderedVideo(queue.getItem().getUrl());
            runOnMain(() -> {
                player.pause();
                context.startActivity(new Intent(context, PlayQueueActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            });
            assertTrue(waitFor(() -> callOnMain(() ->
                    SavedPlaybackTestSupport.controllerReady(player)), 30));
            assertEquals("COMMENTS", prefs.getString(key, null));
            final PlayQueueActivity controller =
                    callOnMain(SavedPlaybackTestSupport::activeQueueActivity);
            assertTrue("saved playback needs a direct popup action", waitFor(() ->
                    callOnMain(() -> popupButtonVisible(controller)), 5));
            final Menu menu = callOnMain(() -> controller.<Toolbar>findViewById(R.id.toolbar)
                    .getMenu());
            assertTrue(callOnMain(() -> menu.findItem(R.id.action_switch_popup).isVisible()));
            assertTrue(callOnMain(() -> menu.findItem(R.id.action_switch_main).isVisible()));
            assertFalse(callOnMain(() -> menu.findItem(R.id.action_data_saver).isVisible()));
            assertFalse(callOnMain(() -> menu.findItem(R.id.action_audio_quality).isVisible()));
            assertFalse(callOnMain(() -> controller.findViewById(R.id.control_recommendation)
                    .isShown()));
            assertFalse(callOnMain(() -> controller.findViewById(R.id.control_auto_queue)
                    .isShown()));
            assertTrue(callOnMain(() -> controller.findViewById(R.id.control_sleep_timer)
                    .isShown()));
            captureIfRequested("offline-controller.png");
            assertEquals(0, network.requests.get());
        } finally {
            prefs.edit().putString(key, previous).apply();
        }
    }

    @Test
    public void savedAudioCanOpenPopupAndReturnToControllerWhilePaused() throws Exception {
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueueActivity controller = openSavedAudioController();
            final Object engine = callOnMain(player::getExoPlayer);
            final PlayQueue queue = callOnMain(player::getPlayQueue);
            assertTrue("missing popup action on saved audio controller", waitFor(() ->
                    callOnMain(() -> popupButtonVisible(controller)), 5));
            PlaybackTestUi.withPopupPermission(context, player, () -> {
                assertTrue(callOnMain(() -> controller.findViewById(R.id.action_switch_popup)
                        .performClick()));
                assertTrue("audio popup did not open", waitFor(() -> callOnMain(() ->
                        player.UIs().get(PopupPlayerUi.class).map(ui ->
                                ui.getBinding().endScreen.isShown()).orElse(false)), 30));
                final PopupPlayerUi popup = callOnMain(() ->
                        player.UIs().get(PopupPlayerUi.class).orElseThrow());
                final PlayerBinding controls = popup.getBinding();
                runOnMain(() -> popup.showControls(0));
                assertTrue("audio popup controls are clipped", waitFor(() -> callOnMain(() ->
                        controls.playPauseButton.getGlobalVisibleRect(new Rect())
                                && controls.playbackSpeed.getGlobalVisibleRect(new Rect())
                                && controls.fullScreenButton.getGlobalVisibleRect(new Rect())), 5));
                captureIfRequested("offline-audio-popup.png");
                runOnMain(() -> popup.hideControls(0, 0));
                assertTrue("controls did not hide", waitFor(() ->
                        callOnMain(() -> !popup.isControlsVisible()), 5));
                captureIfRequested("offline-audio-idle.png");
                assertTrue("saved audio popup is blank once controls hide",
                        callOnMain(() -> popupShowsTitle(popup, player.getVideoTitle())));
                runOnMain(() -> popup.showControls(0));
                assertFalse("the title overlaps the play button",
                        callOnMain(() -> popupShowsTitle(popup, player.getVideoTitle())));
                assertFalse(callOnMain(player::getPlayWhenReady));
                assertTrue(callOnMain(controls.fullScreenButton::performClick));
                assertTrue("audio popup did not return to the controller", waitFor(() ->
                        callOnMain(() -> player.audioPlayerSelected()
                                && player.UIs().get(PopupPlayerUi.class).isEmpty()
                                && SavedPlaybackTestSupport.controllerReady(player)), 30));
                assertFalse(callOnMain(player::getPlayWhenReady));
                assertSame(engine, callOnMain(player::getExoPlayer));
                assertSame(queue, callOnMain(player::getPlayQueue));
            });
            assertEquals(0, network.requests.get());
        }
    }

    private static boolean popupShowsTitle(final PopupPlayerUi popup, final String title) {
        final ArrayList<View> matches = new ArrayList<>();
        popup.getBinding().getRoot().findViewsWithText(matches, title, View.FIND_VIEWS_WITH_TEXT);
        return matches.stream().anyMatch(view -> view.isShown()
                && view.getGlobalVisibleRect(new Rect()));
    }

    private boolean popupButtonVisible(final PlayQueueActivity controller) {
        final View popup = controller.findViewById(R.id.action_switch_popup);
        return popup != null && popup.isShown() && popup.getGlobalVisibleRect(new Rect());
    }

    @Test
    public void savedAudioControllerKeepsPopupAndTimerAcrossRotation() throws Exception {
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueueActivity controller = openSavedAudioController();
            runOnMain(player::setSleepTimerAtEndOfItem);
            assertTrue(callOnMain(player::isSleepTimerAtEndOfItem));
            final Object engine = callOnMain(player::getExoPlayer);
            final PlayQueue queue = callOnMain(player::getPlayQueue);
            final PlayQueueActivity landscape = rotateSavedController(controller,
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE);
            captureIfRequested("offline-controller-landscape.png");
            rotateSavedController(landscape, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                    Configuration.ORIENTATION_PORTRAIT);
            assertFalse(callOnMain(player::getPlayWhenReady));
            assertSame(engine, callOnMain(player::getExoPlayer));
            assertSame(queue, callOnMain(player::getPlayQueue));
            assertEquals(0, network.requests.get());
        }
    }

    private PlayQueueActivity rotateSavedController(final PlayQueueActivity previous,
                                                   final int requested, final int orientation)
            throws Exception {
        final boolean changing = callOnMain(() ->
                previous.getResources().getConfiguration().orientation != orientation);
        runOnMain(() -> previous.setRequestedOrientation(requested));
        assertTrue("saved playback controls were not restored", waitFor(() -> callOnMain(() -> {
            final PlayQueueActivity current = SavedPlaybackTestSupport.activeQueueActivity();
            return current != null && (!changing || current != previous)
                    && current.getResources().getConfiguration().orientation == orientation
                    && SavedPlaybackTestSupport.controllerReady(player)
                    && popupButtonVisible(current)
                    && player.isSleepTimerAtEndOfItem()
                    && current.getString(R.string.personal_sleep_timer_end_of_item).contentEquals(
                            current.<TextView>findViewById(R.id.control_sleep_timer).getText())
                    && current.findViewById(R.id.control_sleep_timer)
                            .getGlobalVisibleRect(new Rect());
        }), 30));
        final PlayQueueActivity current = callOnMain(SavedPlaybackTestSupport::activeQueueActivity);
        runOnMain(() -> {
            assertEquals(View.GONE, current.findViewById(R.id.control_auto_queue).getVisibility());
            assertEquals(View.GONE, current.findViewById(R.id.auto_queue_divider).getVisibility());
            assertEquals(View.GONE, current.findViewById(R.id.control_recommendation)
                    .getVisibility());
        });
        return current;
    }

    private PlayQueueActivity openSavedAudioController() throws Exception {
        final PlayQueue queue = library.queue(save(false));
        runOnMain(() -> NavigationHelper.playOnBackgroundPlayer(context, queue, true,
                null, false));
        assertTrue(waitFor(() -> callOnMain(player::isPlaying), 30));
        runOnMain(() -> {
            player.pause();
            context.startActivity(new Intent(context, PlayQueueActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        });
        assertTrue(waitFor(() -> callOnMain(() ->
                SavedPlaybackTestSupport.controllerReady(player)), 30));
        return callOnMain(SavedPlaybackTestSupport::activeQueueActivity);
    }

    @Test
    public void savedQueueLongPressOffersPlaylistAndRemovalWithoutWebActions() throws Exception {
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueueActivity controller = openSavedAudioController();
            assertTrue(waitFor(() -> callOnMain(() ->
                    controller.findViewById(R.id.itemRoot) != null), 30));
            assertEquals(controller.getString(R.string.offline_audio_copy), callOnMain(() ->
                    controller.<TextView>findViewById(R.id.itemAdditionalDetails)
                            .getText().toString()));
            assertTrue(callOnMain(() -> controller.findViewById(R.id.itemRoot).performLongClick()));
            try {
                assertTrue(waitFor(() -> visibleAction(R.string.play_queue_remove), 10));
                assertTrue(visibleAction(R.string.add_to_playlist));
                assertTrue(visibleAction(R.string.offline_open_list));
                assertFalse(visibleAction(R.string.share));
                assertFalse(visibleAction(R.string.download));
                assertFalse(visibleAction(R.string.show_channel_details));
                captureIfRequested("offline-queue-menu.png");
            } finally {
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(
                        KeyEvent.KEYCODE_BACK);
            }
            assertEquals(0, network.requests.get());
        }
    }

    private boolean visibleAction(final int label) {
        return visibleAction(context.getString(label));
    }

    private boolean visibleAction(final String label) {
        final AccessibilityNodeInfo action = PlaybackTestUi.findNodeByText(label);
        if (action == null) {
            return false;
        }
        action.recycle();
        return true;
    }

    @Test
    public void streamingPreferencesLeaveSavedVideoAndRecoveryUntouched() throws Exception {
        final SharedPreferences prefs = player.getPrefs();
        final String saver = context.getString(R.string.data_saver_key);
        final String quality = context.getString(R.string.audio_quality_key);
        final String previousQuality = prefs.getString(quality, null);
        final boolean hadSaver = prefs.contains(saver);
        final boolean previousSaver = prefs.getBoolean(saver, false);
        final PlayQueue queue = library.queue(save(true));
        try (RejectNetwork network = new RejectNetwork()) {
            runOnMain(() -> prefs.edit().putBoolean(saver, false).apply());
            runOnMain(() -> NavigationHelper.playOnMainPlayer(context, queue, false));
            assertRenderedVideo(queue.getItem().getUrl());
            runOnMain(() -> {
                player.pause();
                player.getExoPlayer().seekTo(1000);
            });
            final PlayQueueItem item = callOnMain(() -> player.getPlayQueue().getItem());
            final long recovery = callOnMain(item::getRecoveryPosition);
            runOnMain(() -> prefs.edit().putBoolean(saver, true).apply());
            assertEquals("saver must not prepare a player switch", recovery,
                    (long) callOnMain(item::getRecoveryPosition));
            runOnMain(() -> prefs.edit().putString(quality, DataSaver.HIGH.equals(previousQuality)
                    ? DataSaver.LOW : DataSaver.HIGH).apply());
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertEquals(PlayerType.MAIN, callOnMain(player::getPlayerType));
            assertEquals(recovery, (long) callOnMain(item::getRecoveryPosition));
            assertFalse(callOnMain(player::getPlayWhenReady));
            assertEquals(1000, callOnMain(() -> player.getExoPlayer().getCurrentPosition()), 300);
            assertEquals(0, network.requests.get());
        } finally {
            runOnMain(() -> {
                final SharedPreferences.Editor editor = prefs.edit().putString(quality,
                        previousQuality);
                (hadSaver ? editor.putBoolean(saver, previousSaver) : editor.remove(saver)).apply();
            });
        }
    }

    @Test
    public void selectedAudioThenVideoRendersVideoOnAutomaticTransition() throws Exception {
        final OfflineStore.Entry audio = save(false);
        final OfflineStore.Entry video = save(true);
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueue queue = library.queueSelected(List.of(audio.id, video.id));
            assertEquals(audio.localUrl(), queue.getItem(0).getUrl());
            assertEquals(video.localUrl(), queue.getItem(1).getUrl());
            runOnMain(() -> NavigationHelper.playOnMainPlayer(context, queue, false));
            assertRenderedVideo(video.localUrl());
            assertEquals(0, network.requests.get());
        }
    }

    @Test
    public void repeatedSaveKeepsItsOccurrenceOnTransitionSeekAndPopup() throws Exception {
        final var wav = SavedPlaybackTestSupport.createSilentWav(context, 30);
        final OfflineStore.Entry repeated;
        try {
            final var store = library.store();
            repeated = store.create("Repeated save", "", 0, wav.toURI().toString(), "audio/wav");
            created.add(repeated.id);
            store.copy(repeated.id, new FileInputStream(wav));
        } finally {
            java.nio.file.Files.deleteIfExists(wav.toPath());
        }
        final var middle = save(false);
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueue queue = library.queueSelected(List.of(repeated.id, middle.id));
            queue.append(List.of(library.queue(repeated).getItem()));
            queue.setIndex(1);
            runOnMain(() -> NavigationHelper.playOnBackgroundPlayer(context, queue, true,
                    null, false));
            assertTrue("automatic transition returned to the first occurrence", waitFor(() ->
                    callOnMain(() -> player.isPlaying() && repeated.localUrl().equals(
                            player.getVideoUrl()) && player.getPlayQueue().getIndex() == 2
                            && player.getExoPlayer().getCurrentMediaItemIndex() == 2), 30));
            final var active = callOnMain(player::getPlayQueue);
            final PlayQueueItem last = active.getItem(2);
            runOnMain(() -> {
                player.pause();
                player.seekTo(5000L);
                context.startActivity(new Intent(context, PlayQueueActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            });
            assertTrue("paused seek moved to the wrong occurrence", waitFor(() -> callOnMain(() ->
                    !player.getPlayWhenReady() && player.getPlayQueue().getItem() == last
                            && player.getExoPlayer().getCurrentMediaItemIndex() == 2
                            && SavedPlaybackTestSupport.controllerReady(player)
                            && popupButtonVisible(SavedPlaybackTestSupport.activeQueueActivity())),
                    30));
            PlaybackTestUi.withPopupPermission(context, player, () -> {
                assertTrue(callOnMain(() -> SavedPlaybackTestSupport.activeQueueActivity()
                        .findViewById(R.id.action_switch_popup).performClick()));
                assertTrue(waitFor(() -> callOnMain(() -> player.popupPlayerSelected()
                        && player.UIs().get(PopupPlayerUi.class).map(ui ->
                        ui.getBinding().endScreen.isShown()).orElse(false)), 30));
                assertSame(active, callOnMain(player::getPlayQueue));
                assertSame(last, active.getItem());
                assertEquals(2, active.getIndex());
                assertEquals(5000L, (long) callOnMain(() ->
                        player.getExoPlayer().getCurrentPosition()), 150L);
                assertFalse(callOnMain(player::getPlayWhenReady));
            });
            assertEquals(0, network.requests.get());
        }
    }

    @Test
    public void audioOnlySaveRetainsAudioPlayerAndAudioDecoder() throws Exception {
        final OfflineStore.Entry audio = save(false);
        try (RejectNetwork network = new RejectNetwork()) {
            final PlayQueue queue = library.queue(audio);
            runOnMain(() -> NavigationHelper.playOnBackgroundPlayer(context, queue, true,
                    null, false));
            assertTrue(waitFor(() -> callOnMain(() -> player.isPlaying()
                    && player.getExoPlayer().getAudioDecoderCounters() != null
                    && player.getExoPlayer().getAudioDecoderCounters()
                            .renderedOutputBufferCount > 0),
                    30));
            runOnMain(() -> {
                assertEquals(PlayerType.AUDIO, player.getPlayerType());
                assertFalse(player.getExoPlayer().getCurrentTracks()
                        .isTypeSelected(C.TRACK_TYPE_VIDEO));
            });
            assertEquals(0, network.requests.get());
        }
    }

    private void assertRenderedVideo(final String url) throws Exception {
        assertTrue("saved video did not render both video and audio", waitFor(
                () -> callOnMain(() -> url.equals(player.getVideoUrl()) && player.isPlaying()
                        && player.getExoPlayer().getVideoDecoderCounters() != null
                        && player.getExoPlayer().getVideoDecoderCounters()
                                .renderedOutputBufferCount > 0
                        && player.getExoPlayer().getAudioDecoderCounters() != null
                        && player.getExoPlayer().getAudioDecoderCounters()
                                .renderedOutputBufferCount > 0), 60));
        runOnMain(() -> {
            assertEquals(PlayerType.MAIN, player.getPlayerType());
            final MainPlayerUi ui = player.UIs().get(MainPlayerUi.class).orElseThrow();
            assertNotNull(ui.getBinding().surfaceView.getHolder().getSurface());
            assertTrue(ui.getBinding().surfaceView.isShown());
            assertEquals(View.VISIBLE, ui.getBinding().playbackEndTime.getVisibility());
            assertTrue(player.getExoPlayer().getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO));
            assertTrue(player.getExoPlayer().getCurrentTracks().isTypeSelected(C.TRACK_TYPE_VIDEO));
        });
    }

    private OfflineStore.Entry save(final boolean video) throws Exception {
        return save(video, "offline-generated-av");
    }

    private OfflineStore.Entry save(final boolean video, final String videoAsset) throws Exception {
        return save(video, videoAsset, "");
    }

    private OfflineStore.Entry save(final boolean video, final String videoAsset,
                                    final String origin) throws Exception {
        return save(video, videoAsset, origin, "Generated offline fixture");
    }

    private OfflineStore.Entry save(final boolean video, final String videoAsset,
                                    final String origin, final String title) throws Exception {
        final boolean webm = "webm".equals(InstrumentationRegistry.getArguments()
                .getString("offlineVideoFixture", "mp4"));
        final String asset = video ? videoAsset + (webm ? ".webm" : ".mp4")
                : "offline-generated-audio.m4a";
        final OfflineStore.Entry entry = library.store().create(title,
                origin, 0, "file:///generated/" + UUID.randomUUID() + "/" + asset,
                video ? webm ? "video/webm" : "video/mp4" : "audio/mp4");
        created.add(entry.id);
        try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open(asset)) {
            library.store().copy(entry.id, input);
        }
        return library.store().get(entry.id);
    }
}
