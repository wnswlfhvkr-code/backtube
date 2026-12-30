package org.schabi.newpipe.player.notification;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.ServiceCompat;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.PlayerService;
import org.schabi.newpipe.player.ui.PlayerUiList;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

public class PlaybackNotificationTest {
    @Test
    public void onlyColdStartNeedsAPlaceholderBeforeThePlayerIsConstructed() {
        final PlayerService service = mock(PlayerService.class, CALLS_REAL_METHODS);
        final Intent play = mock(Intent.class);
        when(play.getBooleanExtra(PlayerService.SHOULD_START_FOREGROUND_EXTRA, false))
                .thenReturn(true);
        final NotificationPlayerUi ui = mock(NotificationPlayerUi.class);
        final List<String> events = new ArrayList<>();
        try (var log = mockStatic(Log.class);
             var notifications = mockStatic(NotificationUtil.class);
             var construction = mockConstruction(Player.class, (player, context) -> {
                 events.add("player");
                 assertEquals(123456, context.arguments().get(3));
                 when(player.UIs()).thenReturn(new PlayerUiList(ui));
             })) {
            notifications.when(() -> NotificationUtil.startForegroundForPlayback(service))
                    .thenAnswer(call -> {
                        events.add("foreground");
                        return 123456;
                    });
            service.onStartCommand(play, 0, 1);
            service.onStartCommand(play, 0, 2);
            assertEquals(List.of("foreground", "player"), events);
            assertEquals(1, construction.constructed().size());
            verify(ui, times(2)).createNotificationAndStartForeground();
        }
    }

    @Test
    public void updatesAndCancellationBelongOnlyToTheCurrentPlayer() throws Exception {
        try (var log = mockStatic(Log.class); var services = mockStatic(ServiceCompat.class)) {
            final int first = updateAndCancel();
            final int next = updateAndCancel();
            assertNotEquals("a delayed dismissal must not target the next player", first, next);
        }
    }

    private int updateAndCancel() throws Exception {
        final Player player = mock(Player.class);
        final Context context = mock(Context.class);
        final PlayerService service = mock(PlayerService.class);
        final SharedPreferences prefs = mock(SharedPreferences.class);
        when(player.getContext()).thenReturn(context);
        when(player.getService()).thenReturn(service);
        when(player.getPrefs()).thenReturn(prefs);
        final NotificationManagerCompat manager = mock(NotificationManagerCompat.class);
        final NotificationCompat.Builder builder = mock(NotificationCompat.Builder.class);
        final Notification notification = mock(Notification.class);
        when(manager.areNotificationsEnabled()).thenReturn(true);
        when(builder.build()).thenReturn(notification);
        final int reservedId = NotificationUtil.startForegroundForPlayback(service);
        final NotificationUtil util = new NotificationUtil(player, reservedId);
        set(util, "notificationManager", manager);
        set(util, "notificationBuilder", builder);

        util.updateThumbnail();
        util.updateThumbnail();
        util.cancelNotificationAndStopForeground();

        final ArgumentCaptor<Integer> ids = ArgumentCaptor.forClass(Integer.class);
        verify(manager, times(2)).notify(ids.capture(), eq(notification));
        final int id = ids.getAllValues().get(0);
        assertNotEquals(0, id);
        assertEquals(reservedId, id);
        assertEquals(id, (int) ids.getAllValues().get(1));
        verify(manager).cancel(id);
        return id;
    }

    private static void set(final NotificationUtil util, final String name,
                            final Object value) throws ReflectiveOperationException {
        final Field field = NotificationUtil.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(util, value);
    }
}
