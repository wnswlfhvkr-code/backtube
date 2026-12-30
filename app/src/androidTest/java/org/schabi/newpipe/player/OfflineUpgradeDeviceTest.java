package org.schabi.newpipe.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNotNull;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.callOnMain;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.runOnMain;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.waitFor;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.os.IBinder;
import android.os.Process;
import android.util.Base64;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.pm.PackageInfoCompat;
import androidx.fragment.app.DialogFragment;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.R;
import org.schabi.newpipe.offline.OfflineLibrary;
import org.schabi.newpipe.offline.OfflineLibraryActivity;
import org.schabi.newpipe.offline.OfflineMediaTag;
import org.schabi.newpipe.offline.OfflineStore;
import org.schabi.newpipe.util.NavigationHelper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Opt in on an empty, disposable debug installation with offlineStoragePhase=seed.
 * Replace the app in place, then run raise, lower and restore in fresh processes.
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class OfflineUpgradeDeviceTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test
    public void limitAndReorderedMediaSurviveUpgradeAndRestart() throws Exception {
        final String phase = InstrumentationRegistry.getArguments()
                .getString("offlineStoragePhase");
        assumeNotNull(phase);
        assertTrue((context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        final long version = PackageInfoCompat.getLongVersionCode(
                context.getPackageManager().getPackageInfo(context.getPackageName(), 0));
        final boolean metadataTest = phase.startsWith("metadata-");
        final SharedPreferences record = context.getSharedPreferences(metadataTest
                ? "generated_offline_metadata" : "generated_offline_upgrade", Context.MODE_PRIVATE);
        final OfflineLibrary library = OfflineLibrary.get(context);
        final OfflineStore store = library.store();
        if ("seed".equals(phase) || "metadata-seed".equals(phase)) {
            assertTrue("requires a clean test shelf", store.list().isEmpty());
            assertTrue(record.getAll().isEmpty());
            final OfflineStore.Entry first = generate(store, 36);
            final OfflineStore.Entry second = generate(store, 45);
            store.move(second.id, -1);
            assertTrue(record.edit().putLong("version", version)
                    .putString("first", second.id).putString("second", first.id)
                    .putString("firstContent", digest(store.file(second)))
                    .putString("secondContent", digest(store.file(first)))
                    .putInt("pid", Process.myPid()).commit());
            assertSaved(record, store);
            if (metadataTest) {
                // Alter only this generated record and keep its exact metadata for repair.
                final File directory = store.file(first).getParentFile();
                final File file = new File(directory, first.id + ".properties");
                final File backup = new File(directory, first.id + ".test-backup");
                assertTrue(!backup.exists() && file.renameTo(backup));
                try (FileOutputStream output = new FileOutputStream(file)) {
                    output.write(("id=" + first.id + "\nstate=INVALID\n")
                            .getBytes(StandardCharsets.UTF_8));
                    output.getFD().sync();
                }
            }
            return;
        }

        assertTrue("expected a new app process", Process.myPid() != record.getInt("pid", -1));
        if (metadataTest) {
            verifyMetadataRecovery(phase, record, library);
            return;
        }
        assertTrue(List.of("raise", "lower", "restore").contains(phase));
        assertTrue("app version did not increase", version > record.getLong("version", -1));
        assertSaved(record, store);
        final OfflineLibraryActivity shelf = (OfflineLibraryActivity)
                InstrumentationRegistry.getInstrumentation().startActivitySync(
                        new Intent(context, OfflineLibraryActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            assertTrue(waitFor(() -> callOnMain(() -> shelf.hasWindowFocus()
                    && shelf.<TextView>findViewById(R.id.offline_storage_summary)
                    .getText().length() > 0), 20));
            // Read the actual persisted limit on each launch. A test-only phase marker could
            // advance despite a lost tap and prevent repeating the failed step.
            if ("raise".equals(phase)) {
                changeLimit(shelf, 500, 2000);
                assertTrue(record.edit().putInt("pid", Process.myPid()).commit());
            } else if ("lower".equals(phase)) {
                changeLimit(shelf, 2000, 1);
                assertBlocked(library);
                assertTrue(record.edit().putInt("pid", Process.myPid()).commit());
            } else {
                assertEquals("restore", phase);
                assertBlocked(library);
                playBothOffline(library);
                assertSaved(record, store);
                changeLimit(shelf, 1, 500);
                for (final String key : List.of("first", "second")) {
                    store.delete(record.getString(key, ""));
                }
                assertTrue(store.list().isEmpty());
                assertTrue(record.edit().clear().commit());
            }
        } finally {
            runOnMain(shelf::finish);
        }
    }

    private void verifyMetadataRecovery(final String phase, final SharedPreferences record,
                                        final OfflineLibrary library) throws Exception {
        final OfflineStore store = library.store();
        assertTrue(record.contains("first") && record.contains("second"));
        if ("metadata-restored".equals(phase)) {
            assertSaved(record, store);
            assertEquals(2, library.queueAll().size());
            for (final String key : List.of("first", "second")) {
                store.delete(record.getString(key, ""));
            }
            assertTrue(store.list().isEmpty());
            assertTrue(record.edit().clear().commit());
            return;
        }
        assertEquals("metadata-read", phase);
        assertEquals(1, store.list().size());
        final OfflineStore.Entry healthy = store.list().get(0);
        assertEquals(record.getString("first", ""), healthy.id);
        assertEquals(record.getString("firstContent", ""), digest(store.file(healthy)));
        assertEquals(1, library.queueAll().size());
        assertEquals(healthy.localUrl(), library.queueAll().getItem().getUrl());
        final String id = UUID.fromString(record.getString("second", "")).toString();
        final File directory = store.file(healthy).getParentFile();
        final File media = new File(directory, id + ".media");
        assertEquals(record.getString("secondContent", ""), digest(media));
        final OfflineLibraryActivity shelf = (OfflineLibraryActivity)
                InstrumentationRegistry.getInstrumentation().startActivitySync(
                        new Intent(context, OfflineLibraryActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            assertTrue(waitFor(() -> callOnMain(() -> shelf.hasWindowFocus()
                    && shelf.findViewById(R.id.offline_storage_warning).isShown()
                    && shelf.findViewById(R.id.offline_play_all).isEnabled()
                    && shelf.findViewById(R.id.offline_saved_rows)
                    .findViewWithTag(healthy.id) != null), 30));
            PlaybackTestUi.captureScreen(context, "offline-index-recovery.png");
        } finally {
            runOnMain(shelf::finish);
        }
        final File backup = new File(directory, id + ".test-backup");
        assertTrue(backup.renameTo(new File(directory, id + ".properties")));
        assertTrue(record.edit().putInt("pid", Process.myPid()).commit());
    }

    private OfflineStore.Entry generate(final OfflineStore store, final int seconds)
            throws Exception {
        final File file = SavedPlaybackTestSupport.createSilentWav(context, seconds);
        try {
            final OfflineStore.Entry entry = store.create("Generated " + seconds + "s", "", 0,
                    Uri.fromFile(file).toString(), "audio/wav");
            store.copy(entry.id, new FileInputStream(file));
            return store.get(entry.id);
        } finally {
            assertTrue(file.delete());
        }
    }

    private static String digest(final File file) throws Exception {
        final MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (FileInputStream input = new FileInputStream(file)) {
            final byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                hash.update(buffer, 0, count);
            }
        }
        return Base64.encodeToString(hash.digest(), Base64.NO_WRAP);
    }

    private static void assertSaved(final SharedPreferences record, final OfflineStore store)
            throws Exception {
        final List<OfflineStore.Entry> items = store.list();
        assertEquals(2, items.size());
        assertEquals(1_296_088L, store.usedBytes());
        for (int i = 0; i < 2; i++) {
            final String key = i == 0 ? "first" : "second";
            final OfflineStore.Entry entry = items.get(i);
            assertEquals(record.getString(key, null), entry.id);
            assertEquals(OfflineStore.State.READY, entry.state);
            assertEquals(record.getString(key + "Content", null), digest(store.file(entry)));
        }
    }

    private static void changeLimit(final OfflineLibraryActivity shelf, final int previous,
                                    final int next) {
        runOnMain(() -> {
            if (!shelf.findViewById(R.id.offline_storage_limit_button).isShown()) {
                assertTrue(shelf.findViewById(R.id.offline_manage).performClick());
            }
            assertTrue(shelf.findViewById(R.id.offline_storage_limit_button).performClick());
            final DialogFragment fragment = (DialogFragment) shelf.getSupportFragmentManager()
                    .findFragmentByTag("offline_storage_limit_dialog");
            assertNotNull(fragment);
            final AlertDialog dialog = (AlertDialog) fragment.requireDialog();
            final EditText input = dialog.findViewById(R.id.offline_storage_limit_input);
            assertEquals(Integer.toString(previous), input.getText().toString());
            input.setText(Integer.toString(next));
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
            final TextView summary = shelf.findViewById(R.id.offline_storage_summary);
            assertEquals(shelf.getString(R.string.offline_summary, 1.296088, next),
                    summary.getText().toString());
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private void assertBlocked(final OfflineLibrary library) throws Exception {
        final File file = SavedPlaybackTestSupport.createSilentWav(context);
        try {
            assertThrows(OfflineStore.StorageFullException.class, () -> library.importUri(
                    Uri.fromFile(file), "Blocked import", "", 0, "audio/wav"));
            assertThrows(OfflineStore.StorageFullException.class, () -> library.beginDownload(
                    "Blocked download", "https://example.invalid/blocked", 0, "video/webm", 1));
            assertEquals(2, library.store().list().size());
            assertEquals(2, library.queueAll().size());
        } finally {
            assertTrue(file.delete());
        }
    }

    private void playBothOffline(final OfflineLibrary library) throws Exception {
        final CountDownLatch ready = new CountDownLatch(1);
        final AtomicReference<PlayerService> service = new AtomicReference<>();
        final ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(final ComponentName name, final IBinder token) {
                service.set(((PlayerService.LocalBinder) token).getService());
                ready.countDown();
            }

            @Override public void onServiceDisconnected(final ComponentName name) {
                service.set(null);
            }
        };
        assertTrue(context.bindService(new Intent(context, PlayerService.class)
                .setAction(PlayerService.BIND_PLAYER_HOLDER_ACTION), connection,
                Context.BIND_AUTO_CREATE));
        try (var network = new SavedPlaybackTestSupport.RejectNetwork()) {
            assertTrue(ready.await(20, TimeUnit.SECONDS));
            final var all = library.queueAll();
            final List<OfflineStore.Entry> items = library.store().list();
            runOnMain(() -> NavigationHelper.playOnBackgroundPlayer(context, all, true));
            for (int index = 0; index < 2; index++) {
                final String url = items.get(index).localUrl();
                if (index > 0) {
                    runOnMain(() -> service.get().getPlayer().playNext());
                }
                assertTrue("the saved copy did not start", waitFor(() -> callOnMain(() -> {
                    final Player player = service.get().getPlayer();
                    return player != null && player.isPlaying() && url.equals(player.getVideoUrl())
                            && player.getCurrentMetadata() instanceof OfflineMediaTag
                            && player.getExoPlayer().getCurrentPosition() > 200;
                }), 25));
            }
            assertEquals(0, network.requests.get());
        } finally {
            runOnMain(() -> {
                if (service.get() != null) {
                    service.get().destroyPlayerAndStopService();
                }
            });
            context.unbindService(connection);
        }
    }
}
