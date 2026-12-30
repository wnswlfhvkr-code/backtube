package org.schabi.newpipe.player.ui;

import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.util.Log;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.RelativeLayout;

import org.junit.Test;
import org.mockito.MockedStatic;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.PlayerBinding;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.views.ExpandableSurfaceView;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Production size callbacks with only Android window and view boundaries mocked. */
public class PlayerUiSizeBoundaryTest {
    @Test
    public void popupHeightUsesUpperClampedWidthAfterScreenShrinks() throws Exception {
        final PopupFixture fixture = new PopupFixture();
        try (MockedStatic<Log> logging = mockStatic(Log.class)) {
            fixture.ui.changePopupSize(1000);
        }

        assertEquals(400, fixture.params.width);
        assertEquals(225, fixture.params.height);
        verify(fixture.surface).setHeights(225, 225);
    }

    @Test
    public void popupHeightUsesMinimumClampedWidth() throws Exception {
        final PopupFixture fixture = new PopupFixture();
        try (MockedStatic<Log> logging = mockStatic(Log.class)) {
            fixture.ui.changePopupSize(80);
        }

        assertEquals(160, fixture.params.width);
        assertEquals(90, fixture.params.height);
    }

    @Test
    public void popupValidWidthKeepsExistingSixteenToNineSize() throws Exception {
        final PopupFixture fixture = new PopupFixture();
        try (MockedStatic<Log> logging = mockStatic(Log.class)) {
            fixture.ui.changePopupSize(320);
        }

        assertEquals(320, fixture.params.width);
        assertEquals(180, fixture.params.height);
    }

    @Test
    public void enlargingPopupAtBottomRightKeepsControlsOnScreen() throws Exception {
        final PopupFixture fixture = new PopupFixture();
        fixture.params.width = 160;
        fixture.params.height = 90;
        fixture.params.x = 240;
        fixture.params.y = 610;
        try (MockedStatic<Log> logging = mockStatic(Log.class)) {
            fixture.ui.changePopupSize(320);
        }

        assertEquals(80, fixture.params.x);
        assertEquals(520, fixture.params.y);
    }

    @Test
    public void pinchKeepsCenterAndDoesNotDriftPastMinimumSize() throws Exception {
        final PopupFixture fixture = new PopupFixture();
        fixture.params.width = 320;
        fixture.params.height = 180;
        fixture.params.x = 40;
        fixture.params.y = 260;
        try (MockedStatic<Log> logging = mockStatic(Log.class)) {
            fixture.ui.changePopupSize(120);
            fixture.ui.changePopupSize(80);
        }

        assertEquals(160, fixture.params.width);
        assertEquals(90, fixture.params.height);
        assertEquals(120, fixture.params.x);
        assertEquals(305, fixture.params.y);
    }

    @Test
    public void popupFitsShortLandscapeScreen() throws Exception {
        final PopupFixture fixture = new PopupFixture();
        set(PopupPlayerUi.class, fixture.ui, "screenHeight", 162);
        try (MockedStatic<Log> logging = mockStatic(Log.class)) {
            fixture.ui.changePopupSize(400);
        }

        assertEquals(288, fixture.params.width);
        assertEquals(162, fixture.params.height);
    }

    @Test
    public void popupFitsScreenNarrowerThanMinimumWidth() throws Exception {
        final PopupFixture fixture = new PopupFixture();
        set(PopupPlayerUi.class, fixture.ui, "screenWidth", 120);
        try (MockedStatic<Log> logging = mockStatic(Log.class)) {
            fixture.ui.changePopupSize(80);
        }

        assertEquals(120, fixture.params.width);
        assertEquals(67, fixture.params.height);
    }

    @Test
    public void popupRestoresVideoIfPausedWhileScreenWasOffButHonorsListeningMode()
            throws Exception {
        final PopupFixture fixture = new PopupFixture();
        final Player player = mock(Player.class);
        set(PlayerUi.class, fixture.ui, "player", player);
        final Intent screen = mock(Intent.class);
        when(player.isPlaying()).thenReturn(true);
        when(screen.getAction()).thenReturn(Intent.ACTION_SCREEN_OFF);
        fixture.ui.onBroadcastReceived(screen);
        verify(player).useVideoAndSubtitles(false);

        when(player.isPlaying()).thenReturn(false);
        when(player.isAudioOnly()).thenReturn(true);
        when(screen.getAction()).thenReturn(Intent.ACTION_SCREEN_ON);
        fixture.ui.onBroadcastReceived(screen);
        verify(player).useVideoAndSubtitles(true);

        when(player.isListeningMode()).thenReturn(true);
        fixture.ui.onBroadcastReceived(screen);
        verify(player, times(1)).useVideoAndSubtitles(true);
    }

    private static final class PopupFixture {
        final PopupPlayerUi ui = mock(PopupPlayerUi.class, CALLS_REAL_METHODS);
        final Context context = mock(Context.class);
        final PlayerBinding binding = mock(PlayerBinding.class);
        final ExpandableSurfaceView surface = mock(ExpandableSurfaceView.class);
        final WindowManager.LayoutParams params = mock(WindowManager.LayoutParams.class);

        PopupFixture() throws Exception {
            final Resources resources = mock(Resources.class);
            final RelativeLayout root = mock(RelativeLayout.class);
            when(context.getResources()).thenReturn(resources);
            when(resources.getDimension(R.dimen.popup_minimum_width)).thenReturn(160f);
            when(binding.getRoot()).thenReturn(root);
            when(root.getParent()).thenReturn(mock(ViewParent.class));
            set(PlayerUi.class, ui, "context", context);
            set(VideoPlayerUi.class, ui, "binding", binding);
            set(PopupPlayerUi.class, ui, "windowManager", mock(WindowManager.class));
            set(PopupPlayerUi.class, ui, "popupLayoutParams", params);
            set(PopupPlayerUi.class, ui, "screenWidth", 400);
            set(PopupPlayerUi.class, ui, "screenHeight", 700);
            set(PlayerBinding.class, binding, "surfaceView", surface);
        }
    }

    private static void set(final Class<?> owner, final Object object, final String name,
                            final Object value) throws Exception {
        final Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }
}
