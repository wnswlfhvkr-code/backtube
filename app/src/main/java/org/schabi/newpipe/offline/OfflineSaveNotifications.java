package org.schabi.newpipe.offline;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.PendingIntentCompat;
import androidx.core.content.ContextCompat;

import org.schabi.newpipe.R;

import java.io.IOException;
import java.util.function.Supplier;

/** Offline save notifications lead to the shelf, without revealing private file names. */
public final class OfflineSaveNotifications {
    private static final String FAILURE_PREFIX = "offline_failed:";

    private OfflineSaveNotifications() {
    }

    public static void showSaved(final Context context, final String title) {
        post(context, "offline_saved", () -> build(context, title));
    }

    public static void showFailure(final Context context, final String id,
                                   final boolean storageFull) {
        post(context, FAILURE_PREFIX + id, () -> buildFailure(context, storageFull));
    }

    public static void clearFailure(final Context context, final String id) {
        final NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.cancel(FAILURE_PREFIX + id, 0);
        }
    }

    private static void post(final Context context, final String tag,
                             final Supplier<Notification> notification) {
        try {
            final NotificationManagerCompat notifications = NotificationManagerCompat.from(context);
            if (notifications.areNotificationsEnabled()
                    && (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context,
                    Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)) {
                notifications.notify(tag, 0, notification.get());
            }
        } catch (final SecurityException ignored) {
            // Revoking notifications must not interrupt a save or block the next download.
        }
    }

    public static void showSavedEntry(final Context context, final String id) {
        try {
            final OfflineStore.Entry entry = OfflineLibrary.get(context).store().get(id);
            if (entry != null && entry.state == OfflineStore.State.READY) {
                showSaved(context, entry.title);
            }
        } catch (final IOException ignored) {
            // The shelf remains available even if completion notification metadata cannot be read.
        }
    }

    static Notification build(final Context context, final String title) {
        return shelfNotification(context)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(context.getString(R.string.offline_saved_complete))
                .setContentText(title)
                .build();
    }

    static Notification buildFailure(final Context context, final boolean storageFull) {
        final String detail = context.getString(storageFull
                ? R.string.offline_storage_full : R.string.offline_failed);
        return shelfNotification(context)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setOnlyAlertOnce(true)
                .setContentTitle(context.getString(storageFull
                        ? R.string.offline_storage_full_title : R.string.download_failed))
                .setContentText(detail)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(detail))
                .build();
    }

    private static NotificationCompat.Builder shelfNotification(final Context context) {
        final Intent intent = new Intent(context, OfflineLibraryActivity.class)
                .setAction(context.getPackageName() + ".OPEN_OFFLINE_LIBRARY")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        final PendingIntent openList = PendingIntentCompat.getActivity(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT, false);
        return new NotificationCompat.Builder(context, context.getString(
                R.string.notification_channel_id))
                .setContentIntent(openList)
                .addAction(android.R.drawable.ic_menu_view,
                        context.getString(R.string.offline_open_list), openList)
                .setAutoCancel(true);
    }
}
