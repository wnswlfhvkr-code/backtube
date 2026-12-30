package org.schabi.newpipe.fragments.detail;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import android.content.SharedPreferences;
import android.os.Handler;

import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;

import org.junit.Test;
import org.mockito.MockedStatic;
import org.schabi.newpipe.BaseFragment;
import org.schabi.newpipe.error.ErrorPanelHelper;
import org.schabi.newpipe.fragments.BaseStateFragment;
import org.schabi.newpipe.util.ExtractorHelper;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.PlayerType;
import org.schabi.newpipe.player.helper.PlayerHolder;
import org.schabi.newpipe.player.playqueue.OfflinePlayQueue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;

import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;

/** Exercises the real restored-fragment worker while UI and extraction are boundaries. */
public class OfflineDetailRestorationTest {
    @Test
    public void passiveConnectionDoesNotReplaceANewSavedPopupWithAPausedMainPlayer()
            throws Exception {
        final PlayerHolder holder = mock(PlayerHolder.class);
        final VideoDetailFragment fragment = savedDetail(holder);
        final Player popup = mock(Player.class, RETURNS_DEEP_STUBS);
        when(popup.popupPlayerSelected()).thenReturn(true);

        fragment.onPlayerConnected(popup, false);

        verifyNoInteractions(holder);
    }

    @Test
    public void explicitSavedVideoSelectionStillOpensMainWhileAnotherPopupIsActive()
            throws Exception {
        final PlayerHolder holder = mock(PlayerHolder.class);
        final VideoDetailFragment fragment = savedDetail(holder);
        final Player popup = mock(Player.class, RETURNS_DEEP_STUBS);
        when(popup.popupPlayerSelected()).thenReturn(true);
        fragment.selectionPending = true;

        fragment.onPlayerConnected(popup, false);

        verify(holder).startService(false, fragment);
    }

    private static VideoDetailFragment savedDetail(final PlayerHolder holder) throws Exception {
        final VideoDetailFragment fragment = mock(VideoDetailFragment.class, CALLS_REAL_METHODS);
        set(VideoDetailFragment.class, fragment, "sleepTimerHandler", mock(Handler.class));
        set(VideoDetailFragment.class, fragment, "playerHolder", holder);
        set(VideoDetailFragment.class, fragment, "currentInfo", mock(StreamInfo.class));
        fragment.playQueue = new OfflinePlayQueue(List.of(new StreamInfoItem(0,
                "backtube-offline:popup", "Saved video", StreamType.VIDEO_STREAM)), 0);
        fragment.setAutoPlay(false);
        return fragment;
    }

    @Test
    public void metadataBeforeConnectionAlsoPreservesAnActivePopup() throws Exception {
        final PlayerHolder holder = mock(PlayerHolder.class);
        final VideoDetailFragment fragment = savedDetail(holder);
        when(holder.getType()).thenReturn(PlayerType.POPUP);

        assertFalse(fragment.shouldOpenSavedVideoInMain());
        fragment.selectionPending = true;
        assertTrue(fragment.shouldOpenSavedVideoInMain());
        fragment.selectionRequestSent = true;
        assertFalse(fragment.shouldOpenSavedVideoInMain());

        when(holder.getType()).thenReturn(null);
        assertTrue(fragment.shouldOpenSavedVideoInMain());
        when(holder.getType()).thenReturn(PlayerType.MAIN);
        assertTrue(fragment.shouldOpenSavedVideoInMain());
    }

    @Test
    public void restoredVideoQueueLoadsLocalMetadataInsteadOfRedirectingToAudio() throws Exception {
        final VideoDetailFragment fragment = mock(VideoDetailFragment.class, CALLS_REAL_METHODS);
        final AppCompatActivity activity = mock(AppCompatActivity.class);
        final String url = "backtube-offline:restored-video";
        final OfflinePlayQueue queue = new OfflinePlayQueue(List.of(new StreamInfoItem(0,
                url, "Saved video", StreamType.VIDEO_STREAM)), 0);
        set(BaseFragment.class, fragment, "activity", activity);
        set(VideoDetailFragment.class, fragment, "url", url);
        set(VideoDetailFragment.class, fragment, "playQueue", queue);
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(scheduler -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(scheduler -> Schedulers.trampoline());
        try (MockedStatic<PreferenceManager> preferences = mockStatic(PreferenceManager.class);
                MockedStatic<ExtractorHelper> extraction = mockStatic(ExtractorHelper.class);
                MockedStatic<NavigationHelper> navigation = mockStatic(NavigationHelper.class)) {
            preferences.when(() -> PreferenceManager.getDefaultSharedPreferences(activity))
                    .thenReturn(mock(SharedPreferences.class));
            extraction.when(() -> ExtractorHelper.getStreamInfo(0, url, false))
                    .thenReturn(Single.never());
            final Method worker = VideoDetailFragment.class
                    .getDeclaredMethod("runWorker", boolean.class, boolean.class);
            worker.setAccessible(true);
            worker.invoke(fragment, false, false);
            extraction.verify(() -> ExtractorHelper.getStreamInfo(0, url, false));
            navigation.verifyNoInteractions();
        } finally {
            RxAndroidPlugins.reset();
        }
    }

    @Test
    public void restoredInternalDetailRedirectsOnceWithoutStartingOnlineWorker() throws Exception {
        final VideoDetailFragment fragment = mock(VideoDetailFragment.class, CALLS_REAL_METHODS);
        final AppCompatActivity activity = mock(AppCompatActivity.class);
        final AtomicBoolean loading = new AtomicBoolean(true);
        final String url = "backtube-offline:restored-fixture";
        set(BaseFragment.class, fragment, "activity", activity);
        set(BaseStateFragment.class, fragment, "isLoading", loading);
        set(BaseStateFragment.class, fragment, "errorPanelHelper", mock(ErrorPanelHelper.class));
        set(VideoDetailFragment.class, fragment, "url", url);
        set(VideoDetailFragment.class, fragment, "title", "Saved title");
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(scheduler -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(scheduler -> Schedulers.trampoline());
        try (MockedStatic<PreferenceManager> preferences = mockStatic(PreferenceManager.class);
                MockedStatic<ExtractorHelper> extraction = mockStatic(ExtractorHelper.class);
                MockedStatic<NavigationHelper> navigation = mockStatic(NavigationHelper.class)) {
            preferences.when(() -> PreferenceManager.getDefaultSharedPreferences(activity))
                    .thenReturn(mock(SharedPreferences.class));
            extraction.when(() -> ExtractorHelper.getStreamInfo(
                            anyInt(), anyString(), anyBoolean()))
                    .thenReturn(Single.never());
            final Method worker = VideoDetailFragment.class
                    .getDeclaredMethod("runWorker", boolean.class, boolean.class);
            worker.setAccessible(true);
            worker.invoke(fragment, false, false);
            worker.invoke(fragment, false, false);
            extraction.verifyNoInteractions();
            navigation.verify(() -> NavigationHelper.openVideoDetail(activity,
                    0, url, "Saved title", null, false, false), times(1));
            assertFalse(loading.get());
        } finally {
            RxAndroidPlugins.reset();
        }
    }

    private static void set(final Class<?> owner, final Object target, final String name,
                            final Object value) throws Exception {
        final Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
