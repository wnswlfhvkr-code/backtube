package org.schabi.newpipe.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;
import androidx.core.app.NotificationManagerCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.R;
import org.schabi.newpipe.streams.io.StoredFileHelper;

import java.io.File;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import us.shandian.giga.get.DownloadMission;
import us.shandian.giga.service.DownloadManager;
import us.shandian.giga.util.Utility;

/** Exercise the real service, serialized resume record, overflow menu and shelf on a debug app. */
@RunWith(AndroidJUnit4.class)
public class OfflineQuotaRetryDeviceTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private OfflineLibraryActivity shelf;

    @Test
    public void retryAfterReceivingLastByteFinishesWithoutANetwork() throws Exception {
        assertTrue(context.getPackageName().contains(".debug."));
        final OfflineLibrary library = OfflineLibrary.get(context);
        final OfflineStore store = library.store();
        final String phase = InstrumentationRegistry.getArguments()
                .getString("offlineQuotaPhase", "single");
        final boolean recovering = "restart".equals(phase);
        final SharedPreferences marker = context.getSharedPreferences("offline_quota_test",
                Context.MODE_PRIVATE);
        final int previousLimit;
        final int previousItems;
        final OfflineStore.Entry entry;
        if (recovering) {
            assertTrue(marker.contains("id"));
            assertTrue(marker.getInt("pid", -1) != android.os.Process.myPid());
            previousLimit = marker.getInt("limit", 0);
            previousItems = marker.getInt("items", -1);
            entry = store.get(marker.getString("id", ""));
            assertNotNull(entry);
            assertEquals("Generated capacity test", entry.title);
            assertEquals(1, library.storageLimitMb());
        } else {
            assertFalse("finish the held fixture first", marker.contains("id"));
            previousLimit = library.storageLimitMb();
            previousItems = store.list().size();
            assertTrue(previousLimit > 1);
            entry = store.beginDownload("Generated capacity test", "", 0, "audio/wav");
        }
        final File file = store.file(entry);
        final Field managerField = OfflineLibraryActivity.class.getDeclaredField("downloadManager");
        managerField.setAccessible(true);
        boolean held = false;
        try {
            shelf = (OfflineLibraryActivity) instrumentation.startActivitySync(
                    new Intent(context, OfflineLibraryActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            await(() -> shelf.hasWindowFocus() && managerField.get(shelf) != null);
            final DownloadManager manager = main(() -> (DownloadManager) managerField.get(shelf));
            final DownloadMission mission;
            if (recovering) {
                mission = manager.getOfflineMission(entry.id);
                assertNotNull("the service lost the received file on restart", mission);
                assertTrue(mission.isFinished());
                assertEquals(1_000_001L, mission.length);
                assertEquals(mission.length, mission.done);
            } else {
                mission = finishOverLimit(library, entry, file, manager);
                if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
                    await(() -> capacityNotification() != null);
                    final Notification alert = capacityNotification();
                    assertNotNull(alert.contentIntent);
                    assertFalse(alert.extras.toString().contains(file.getName()));
                }
            }
            final File resume = mission.metadata;
            assertTrue(resume.isFile());
            assertEquals(DownloadMission.ERROR_INSUFFICIENT_STORAGE, mission.errCode);
            assertFalse(mission.enqueued);
            assertFalse(mission.running);
            final DownloadMission restored = Utility.readFromFile(resume);
            assertNotNull(restored);
            assertTrue(restored.isFinished());
            assertEquals(DownloadMission.ERROR_INSUFFICIENT_STORAGE, restored.errCode);
            assertEquals(mission.length, file.length());
            assertEquals(OfflineStore.State.DOWNLOADING, store.get(entry.id).state);
            await(() -> {
                final View row = row(entry.id);
                return row != null && row.findViewById(R.id.offline_item_menu).isShown()
                        && !row.findViewById(R.id.offline_item_progress).isShown()
                        && !row.findViewById(R.id.itemRoot).isClickable();
            });
            if ("hold".equals(phase)) {
                assertTrue(marker.edit().putString("id", entry.id)
                        .putInt("limit", previousLimit).putInt("items", previousItems)
                        .putInt("pid", android.os.Process.myPid()).commit());
                held = true;
                return;
            }

            tapRetry(entry.id);
            await(() -> capacityDialog() != null);
            main(() -> {
                final AlertDialog dialog = (AlertDialog) capacityDialog().requireDialog();
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
                return null;
            });
            assertTrue(resume.exists());
            assertEquals(mission.length, file.length());
            assertEquals(previousItems + 1, store.list().size());
            await(() -> storageLimitDialog() != null);
            main(() -> {
                final AlertDialog dialog = (AlertDialog) storageLimitDialog().requireDialog();
                final EditText input = dialog.findViewById(R.id.offline_storage_limit_input);
                assertEquals("1", input.getText().toString());
                input.setText(Integer.toString(previousLimit));
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                return null;
            });
            await(() -> shelf.hasWindowFocus() && library.storageLimitMb() == previousLimit);
            tapRetry(entry.id);
            await(() -> manager.getOfflineMission(entry.id) == null
                    && row(entry.id) != null && row(entry.id).findViewById(R.id.itemRoot)
                    .isClickable() && capacityNotification() == null);
            assertFalse(mission.mobileDataApproved);
            assertFalse(resume.exists());
            assertNull(mission.errObject);
            assertEquals(DownloadMission.ERROR_NOTHING, mission.errCode);
            assertEquals(OfflineStore.State.READY, store.get(entry.id).state);
            assertEquals(previousItems + 1, store.list().size());
            assertEquals(mission.length, file.length());
            manager.resumeMission(mission);
            assertNull(manager.getOfflineMission(entry.id));
            assertEquals(previousItems + 1, store.list().size());
        } finally {
            if (!held) {
                library.setStorageLimitMb(previousLimit);
                final DownloadManager manager = shelf == null ? null : main(
                        () -> (DownloadManager) managerField.get(shelf));
                if (manager != null) {
                    final DownloadMission pending = manager.getOfflineMission(entry.id);
                    if (pending != null) {
                        manager.deleteMission(pending, true);
                    }
                }
                store.delete(entry.id);
                OfflineSaveNotifications.clearFailure(context, entry.id);
                if (recovering) {
                    assertTrue(marker.edit().clear().commit());
                }
            }
            if (shelf != null) {
                main(() -> {
                    shelf.finish();
                    return null;
                });
            }
        }
    }

    private DownloadMission finishOverLimit(final OfflineLibrary library,
                                             final OfflineStore.Entry entry, final File file,
                                             final DownloadManager manager) throws Exception {
        final StoredFileHelper storage = new StoredFileHelper(context, null,
                Uri.fromFile(file), "offline:" + entry.id);
        final DownloadMission mission = new DownloadMission(
                new String[]{"https://example.invalid/never-requested"}, storage, 'a', null);
        // All bytes are generated locally before handing the mission to the service.
        mission.current = mission.urls.length;
        mission.length = 1_000_001L;
        mission.done = mission.length;
        mission.enqueued = false;
        try (RandomAccessFile generated = new RandomAccessFile(file, "rw")) {
            generated.setLength(mission.length);
        }
        final Method start = DownloadManager.class.getDeclaredMethod(
                "startMission", DownloadMission.class);
        start.setAccessible(true);
        start.invoke(manager, mission);
        assertEquals(mission, manager.getOfflineMission(entry.id));
        assertTrue(mission.metadata.isFile());
        library.setStorageLimitMb(1);
        final Method finish = DownloadMission.class.getDeclaredMethod("notifyFinished");
        finish.setAccessible(true);
        finish.invoke(mission);
        return mission;
    }

    private OfflineLibraryActivity.StorageLimitDialog storageLimitDialog() {
        return (OfflineLibraryActivity.StorageLimitDialog) shelf.getSupportFragmentManager()
                .findFragmentByTag("offline_storage_limit_dialog");
    }

    private OfflineLibraryActivity.CapacityDialog capacityDialog() {
        return (OfflineLibraryActivity.CapacityDialog) shelf.getSupportFragmentManager()
                .findFragmentByTag("offline_capacity_dialog");
    }

    private Notification capacityNotification() {
        final NotificationManager manager = context.getSystemService(NotificationManager.class);
        for (final var active : manager.getActiveNotifications()) {
            final Notification notification = active.getNotification();
            if (context.getString(R.string.offline_storage_full)
                    .equals(notification.extras.getString(Notification.EXTRA_TEXT))) {
                return notification;
            }
        }
        return null;
    }

    private View row(final String id) {
        return shelf.findViewById(R.id.offline_saved_rows).findViewWithTag(id);
    }

    private void tapRetry(final String id) throws Exception {
        assertTrue(main(() -> row(id).findViewById(R.id.offline_item_menu).performClick()));
        OfflineShelfTestUi.tapVisibleAction(context.getString(R.string.retry));
    }

    private void await(final Callable<Boolean> condition) throws Exception {
        final long deadline = SystemClock.uptimeMillis() + 20_000;
        while (!main(condition) && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(80);
        }
        assertTrue("offline registration condition timed out", main(condition));
    }

    private <T> T main(final Callable<T> action) throws Exception {
        final FutureTask<T> task = new FutureTask<>(action);
        instrumentation.runOnMainSync(task);
        return task.get(10, TimeUnit.SECONDS);
    }
}
