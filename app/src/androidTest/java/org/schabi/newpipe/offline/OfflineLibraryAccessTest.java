package org.schabi.newpipe.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;
import androidx.annotation.StringRes;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.RecyclerView;
import androidx.lifecycle.ViewModelProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.App;
import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.download.DownloadDialog;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.player.PlaybackTestUi;
import org.schabi.newpipe.util.AudioTrackAdapter.AudioTracksWrapper;

import java.io.File;
import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.TestScheduler;

/** Access paths use a generated WAV only; no remote media is downloaded. */
@RunWith(AndroidJUnit4.class)
public class OfflineLibraryAccessTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private OfflineLibrary library;
    private OfflineStore.Entry saved;
    private File source;
    private final List<File> additionalSources = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        library = OfflineLibrary.get(context);
        source = File.createTempFile("offline-access-", ".wav", context.getCacheDir());
        final int length = 16000;
        final ByteBuffer wav = ByteBuffer.allocate(44 + length).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + length)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(8000).putInt(16000)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(length);
        try (FileOutputStream out = new FileOutputStream(source)) {
            out.write(wav.array());
        }
        saved = library.store().create("Generated offline access WAV", "", 0,
                Uri.fromFile(source).toString(), "audio/wav");
        try (FileInputStream input = new FileInputStream(source)) {
            library.store().copy(saved.id, input);
        }
    }

    @After
    public void tearDown() throws Exception {
        main(() -> {
            for (final Stage stage : Stage.values()) {
                if (stage == Stage.DESTROYED || stage == Stage.PRE_ON_CREATE) {
                    continue;
                }
                for (final Activity activity : new ArrayList<>(ActivityLifecycleMonitorRegistry
                        .getInstance().getActivitiesInStage(stage))) {
                    if (!activity.isFinishing() && (activity instanceof MainActivity
                            || activity instanceof OfflineLibraryActivity)) {
                        activity.finish();
                    }
                }
            }
            return null;
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        for (final File extra : additionalSources) {
            extra.delete();
        }
        if (saved != null) {
            library.store().delete(saved.id);
        }
        if (source != null) {
            source.delete();
        }
    }

    @Test
    public void mainDrawerOpensSavedListWithoutADownloadDialog() throws Exception {
        launchMain();
        await(() -> {
            final MainActivity activity = active(MainActivity.class);
            final View drawer = activity == null ? null
                    : activity.findViewById(R.id.drawer_layout);
            return drawer != null && drawer.isAttachedToWindow()
                    && drawer.getWidth() > 0 && drawer.getParent() instanceof DrawerLayout;
        });
        main(() -> {
            // The include in activity_main overrides the NavigationView root's navigation ID.
            final View drawer = active(MainActivity.class).findViewById(R.id.drawer_layout);
            ((DrawerLayout) drawer.getParent()).openDrawer(drawer, false);
            return null;
        });
        tapText(R.string.offline_library, R.id.drawer_layout);
        awaitShelf();
        assertTrue(source.isFile());
        assertEquals(OfflineStore.State.READY, library.store().get(saved.id).state);
    }

    @Test
    public void savedNotificationActionAndContentOpenThePersistentList() throws Exception {
        launchMain();
        final Notification notification = OfflineSaveNotifications.build(context, saved.title);
        assertEquals(context.getString(R.string.offline_open_list), notification.actions[0].title);
        notification.actions[0].actionIntent.send();
        awaitShelf();
        main(() -> {
            active(OfflineLibraryActivity.class).finish();
            return null;
        });
        await(() -> active(MainActivity.class) != null);
        notification.contentIntent.send();
        awaitShelf();
        assertEquals(OfflineStore.State.READY, library.store().get(saved.id).state);
    }

    @Test
    public void offlineSelectorKeepsItsModeAfterRotation() throws Exception {
        launchMain();
        final StreamInfo info = new StreamInfo(1, "offline-selector-fixture", "fixture",
                StreamType.AUDIO_STREAM, "Generated selection WAV", "fixture", 0);
        info.setAudioStreams(List.of(new AudioStream.Builder().setId("local-audio")
                .setContent(Uri.fromFile(source).toString(), true).setMediaFormat(MediaFormat.WAV)
                .setAverageBitrate(128).build()));
        final DownloadDialog dialog = main(() ->
                DownloadDialog.forOffline(active(MainActivity.class), info));
        // This owned file already has known metadata; HTTP HEAD cannot inspect a file URI.
        // The wrapper is saved with the dialog, so rotation retains the generated file size.
        final Field audioTracks = DownloadDialog.class.getDeclaredField("wrappedAudioTracks");
        audioTracks.setAccessible(true);
        final AudioTracksWrapper tracks = (AudioTracksWrapper) audioTracks.get(dialog);
        final var audio = tracks.getTracksList().get(0);
        audio.setSize(audio.getStreamsList().get(0), source.length());
        main(() -> {
            final MainActivity activity = active(MainActivity.class);
            dialog.show(activity.getSupportFragmentManager(), "offline_access_selector");
            return null;
        });
        await(this::offlineSelectorVisible);
        main(() -> {
            active(MainActivity.class).setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            return null;
        });
        await(() -> active(MainActivity.class) != null && active(MainActivity.class).getResources()
                .getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE
                && offlineSelectorVisible());
    }

    @Test
    public void savedOrderControlsAndWholePlayCountSurviveRotation() throws Exception {
        final OfflineStore.Entry second = newGeneratedEntry("Generated second saved WAV");
        try {
            try (FileInputStream input = new FileInputStream(source)) {
                library.store().copy(second.id, input);
            }
            InstrumentationRegistry.getInstrumentation().startActivitySync(new Intent(context,
                    OfflineLibraryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            awaitShelf();
            await(() -> active(OfflineLibraryActivity.class)
                    .findViewById(R.id.offline_saved_rows).findViewWithTag(second.id) != null);
            main(() -> {
                final OfflineLibraryActivity shelf = active(OfflineLibraryActivity.class);
                final View row = shelf.findViewById(R.id.offline_saved_rows)
                        .findViewWithTag(second.id);
                final View handle = row.findViewById(R.id.itemHandle);
                final View menu = row.findViewById(R.id.offline_item_menu);
                final View playableRow = row.findViewById(R.id.itemRoot);
                final float density = shelf.getResources().getDisplayMetrics().density;
                assertTrue(handle.getWidth() >= 48 * density);
                assertTrue(handle.getHeight() >= 48 * density);
                assertTrue(menu.getHeight() >= 48 * density);
                assertTrue(handle.getContentDescription().toString().contains(second.title));
                assertTrue(shelf.findViewById(R.id.offline_play_all).isEnabled());
                assertTrue(playableRow.performAccessibilityAction(R.id.offline_move_up, null));
                return null;
            });
            await(() -> {
                try {
                    final List<OfflineStore.Entry> order = library.store().list();
                    int firstIndex = -1;
                    int secondIndex = -1;
                    for (int i = 0; i < order.size(); i++) {
                        if (order.get(i).id.equals(saved.id)) {
                            firstIndex = i;
                        } else if (order.get(i).id.equals(second.id)) {
                            secondIndex = i;
                        }
                    }
                    return secondIndex >= 0 && secondIndex + 1 == firstIndex;
                } catch (final java.io.IOException error) {
                    return false;
                }
            });
            final OfflineStore reopened = new OfflineStore(new File(context.getFilesDir(),
                    "offline"), OfflineStore.DEFAULT_LIMIT);
            assertEquals(library.store().list().get(0).id, reopened.list().get(0).id);
            assertEquals(reopened.list().stream()
                    .filter(entry -> entry.state == OfflineStore.State.READY).count(),
                    library.queueAll().size());
            main(() -> {
                active(OfflineLibraryActivity.class)
                        .setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                return null;
            });
            await(() -> active(OfflineLibraryActivity.class) != null
                    && active(OfflineLibraryActivity.class).getResources().getConfiguration()
                    .orientation == Configuration.ORIENTATION_LANDSCAPE);
            // Show the newly moved first title before requesting focus on the next row.
            awaitShelf(second.title);
            captureShelf("offline-saved-landscape.png");
            awaitShelf();
            final int playable = library.queueAll().size();
            main(() -> {
                final var shelf = active(OfflineLibraryActivity.class);
                final TextView count = shelf.findViewById(R.id.offline_playable_count);
                assertEquals(shelf.getString(R.string.offline_playable_count, playable),
                        count.getText().toString());
                final TextView play = shelf.findViewById(R.id.offline_play_all);
                assertEquals(shelf.getString(R.string.offline_play_all_count, playable),
                        play.getText().toString());
                assertReachable(play, "play all with count");
                assertReachable(shelf.findViewById(R.id.offline_select), "select");
                assertReachable(shelf.findViewById(R.id.offline_manage), "manage");
                final RecyclerView list = shelf.findViewById(R.id.offline_saved_rows);
                final View menu = list.getChildAt(0).findViewById(R.id.offline_item_menu);
                final Rect bounds = new Rect();
                final boolean visible = menu.getGlobalVisibleRect(bounds);
                assertTrue("saved item menu clipped in landscape to " + bounds.height()
                                + " of " + menu.getHeight() + " in " + list.getHeight(),
                        visible && bounds.height() == menu.getHeight() && bounds.width() > 0);
                assertTrue(shelf.findViewById(R.id.offline_select).performClick());
                return null;
            });
            await(() -> active(OfflineLibraryActivity.class)
                    .findViewById(R.id.offline_play_selected).isLaidOut());
            captureShelf("offline-select-landscape.png");
            main(() -> {
                final var shelf = active(OfflineLibraryActivity.class);
                final RecyclerView list = shelf.findViewById(R.id.offline_saved_rows);
                final View item = list.getChildAt(0);
                final int target = Math.round(
                        48 * shelf.getResources().getDisplayMetrics().density);
                final Rect visible = new Rect();
                assertTrue("no selectable row", item != null && item.getGlobalVisibleRect(visible)
                        && visible.height() >= target);
                assertReachable(shelf.findViewById(R.id.offline_play_selected), "play selected");
                assertReachable(shelf.findViewById(R.id.offline_clear_selection), "clear");
                assertReachable(shelf.findViewById(R.id.offline_cancel_selection), "cancel");
                return null;
            });
        } finally {
            library.store().delete(second.id);
        }
    }

    @Test
    public void savedRowsHaveCompactPlaybackAndSeparateManagementTargets() throws Exception {
        InstrumentationRegistry.getInstrumentation().startActivitySync(new Intent(context,
                OfflineLibraryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        awaitShelf();
        main(() -> {
            final OfflineLibraryActivity shelf = active(OfflineLibraryActivity.class);
            final View row = shelf.findViewById(R.id.offline_saved_rows)
                    .findViewWithTag(saved.id);
            assertTrue(row.findViewById(R.id.itemRoot).hasOnClickListeners());
            final AccessibilityNodeInfo node = row.findViewById(R.id.itemRoot)
                    .createAccessibilityNodeInfo();
            assertTrue(node.getActionList().stream().anyMatch(action -> action.getId()
                    == AccessibilityNodeInfo.ACTION_CLICK && action.getLabel() != null
                    && context.getString(R.string.offline_audio_play)
                            .contentEquals(action.getLabel())));
            assertTrue(row.findViewById(R.id.offline_item_menu).hasOnClickListeners());
            assertTrue(row.findViewById(R.id.itemHandle).hasOnClickListeners());
            assertTrue(row.findViewById(R.id.itemThumbnailView).isShown());
            final float density = shelf.getResources().getDisplayMetrics().density;
            assertTrue("saved row must stay compact", row.getHeight() <= 80 * density);
            final Rect handle = new Rect();
            final Rect menu = new Rect();
            row.findViewById(R.id.itemHandle).getGlobalVisibleRect(handle);
            row.findViewById(R.id.offline_item_menu).getGlobalVisibleRect(menu);
            assertFalse("handle and menu targets overlap", Rect.intersects(handle, menu));
            assertTrue(!shelf.findViewById(R.id.offline_storage_summary).isShown());
            assertTrue(shelf.findViewById(R.id.offline_play_all).isShown());
            shelf.findViewById(R.id.offline_manage).performClick();
            assertTrue(shelf.findViewById(R.id.offline_storage_summary).isShown());
            return null;
        });
    }

    @Test
    public void savedSizeRemainsVisibleAndEmptyShelfDisablesUnavailableActions() throws Exception {
        final OfflineLibraryActivity shelf = (OfflineLibraryActivity)
                InstrumentationRegistry.getInstrumentation().startActivitySync(
                        new Intent(context, OfflineLibraryActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        awaitShelf();
        main(() -> {
            final View row = shelf.findViewById(R.id.offline_saved_rows)
                    .findViewWithTag(saved.id);
            final TextView details = row.findViewById(R.id.itemAdditionalDetails);
            assertEquals(shelf.getString(R.string.offline_audio_play) + " · "
                    + shelf.getString(R.string.offline_size_kb, 16), details.getText().toString());
            for (int n = 0; n < details.getLineCount(); n++) {
                assertEquals("visible file size", 0, details.getLayout().getEllipsisCount(n));
            }
            assertTrue(row.findViewById(R.id.itemRoot).getContentDescription()
                    .toString().contains(shelf.getString(R.string.offline_ready)));
            assertTrue(shelf.findViewById(R.id.offline_select).isEnabled());
            assertTrue(shelf.findViewById(R.id.offline_select).performClick());
            assertTrue(shelf.findViewById(R.id.offline_play_selected).isShown());
            return null;
        });
        library.store().delete(saved.id);
        if (library.store().list().isEmpty()) {
            await(() -> !shelf.findViewById(R.id.offline_play_all).isEnabled()
                    && !shelf.findViewById(R.id.offline_select).isEnabled());
            main(() -> {
                final View picker = shelf.findViewById(R.id.offline_empty_import);
                assertTrue("an empty shelf must offer import", picker.isShown()
                        && picker.isEnabled() && picker.hasOnClickListeners());
                assertFalse(shelf.findViewById(R.id.offline_play_selected).isShown());
                assertTrue(shelf.findViewById(R.id.offline_manage).isShown());
                shelf.findViewById(R.id.offline_manage).performClick();
                assertFalse(picker.isShown());
                assertFalse(shelf.findViewById(R.id.offline_delete_all).isEnabled());
                return null;
            });
        }
    }

    @Test
    public void emptyShelfImportAndSettingsStayReachableInLandscape() throws Exception {
        assertTrue(context.getPackageName().contains(".debug."));
        assertEquals(List.of(saved.id), savedIds());
        library.store().delete(saved.id);
        final var original = InstrumentationRegistry.getInstrumentation().startActivitySync(
                new Intent(context, OfflineLibraryActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        main(() -> {
            original.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            return null;
        });
        await(() -> {
            final var shelf = active(OfflineLibraryActivity.class);
            if (shelf == null || !shelf.hasWindowFocus() || shelf.getResources()
                    .getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE) {
                return false;
            }
            // The configuration can change while the old portrait layout is still attached.
            final View picker = shelf.findViewById(R.id.offline_empty_import);
            final View window = picker.getRootView();
            return window.getWidth() > window.getHeight() && picker.isShown()
                    && picker.isLaidOut() && picker.getGlobalVisibleRect(new Rect());
        });
        main(() -> {
            final var shelf = active(OfflineLibraryActivity.class);
            final View picker = shelf.findViewById(R.id.offline_empty_import);
            final int target = Math.round(48 * shelf.getResources().getDisplayMetrics().density);
            final Rect bounds = new Rect();
            assertTrue("no visible import target", picker.getGlobalVisibleRect(bounds));
            assertTrue("import is clipped to " + bounds.height() + " px, expected " + target,
                    bounds.height() >= target);
            assertFalse(shelf.findViewById(R.id.offline_play_all).isShown());
            assertFalse(shelf.findViewById(R.id.offline_select).isShown());
            return null;
        });
        captureShelf("offline-empty-landscape.png");
        assertTrue(main(() -> active(OfflineLibraryActivity.class)
                .findViewById(R.id.offline_manage).performClick()));
        await(() -> active(OfflineLibraryActivity.class)
                .findViewById(R.id.offline_storage_limit_button).isShown());
        recreateShelf();
        await(() -> {
            final var shelf = active(OfflineLibraryActivity.class);
            return shelf != null && shelf.hasWindowFocus()
                    && shelf.findViewById(R.id.offline_storage_limit_button).isShown();
        });
        main(() -> {
            final var shelf = active(OfflineLibraryActivity.class);
            final View limit = shelf.findViewById(R.id.offline_storage_limit_button);
            limit.requestRectangleOnScreen(new Rect(0, 0, limit.getWidth(), limit.getHeight()),
                    true);
            final Rect visible = new Rect();
            assertTrue("limit setting clipped after restoring settings",
                    limit.getGlobalVisibleRect(visible) && visible.height() == limit.getHeight());
            return null;
        });
        checkCompactLimitDialog();
    }

    private void captureShelf(final String name) throws Exception {
        if (Boolean.parseBoolean(InstrumentationRegistry.getArguments()
                .getString("captureOfflinePlayback"))) {
            PlaybackTestUi.captureScreen(context, name);
        }
    }

    private void checkCompactLimitDialog() throws Exception {
        final int previous = library.storageLimitMb();
        final AlertDialog dialog = main(() -> openStorageLimitDialog(
                active(OfflineLibraryActivity.class)));
        await(() -> dialog.findViewById(R.id.offline_storage_limit_input).isLaidOut()
                && dialog.getButton(AlertDialog.BUTTON_POSITIVE).hasWindowFocus());
        captureShelf("offline-limit-landscape.png");
        main(() -> {
            final EditText input = dialog.findViewById(R.id.offline_storage_limit_input);
            assertReachable(input, "storage input");
            assertReachable(dialog.getButton(AlertDialog.BUTTON_POSITIVE), "save");
            input.setText("1234");
            return null;
        });
        recreateShelf();
        await(() -> {
            final var shelf = active(OfflineLibraryActivity.class);
            final AlertDialog current = shelf == null ? null : storageLimitDialog(shelf);
            return current != null && current.isShowing()
                    && current.getButton(AlertDialog.BUTTON_NEGATIVE).hasWindowFocus();
        });
        main(() -> {
            final var restored = storageLimitDialog(active(OfflineLibraryActivity.class));
            final EditText input = restored.findViewById(R.id.offline_storage_limit_input);
            assertEquals("1234", input.getText().toString());
            assertReachable(input, "restored storage input");
            final View cancel = restored.getButton(AlertDialog.BUTTON_NEGATIVE);
            assertReachable(cancel, "cancel");
            cancel.performClick();
            return null;
        });
        assertEquals(previous, library.storageLimitMb());
    }

    private static void assertReachable(final View control, final String name) {
        control.requestRectangleOnScreen(new Rect(0, 0, control.getWidth(),
                control.getHeight()), true);
        final Rect bounds = new Rect();
        final boolean visible = control.getGlobalVisibleRect(bounds);
        assertTrue(name + " clipped to " + bounds.height() + " of " + control.getHeight(),
                visible && bounds.height() == control.getHeight() && bounds.width() > 0);
    }

    @Test
    public void deleteAllOnlyRemovesTheItemsVisibleAtConfirmation() throws Exception {
        assertTrue("use only a disposable debug app", context.getPackageName().contains(".debug."));
        // Never confirm deletion unless this test owns the entire visible shelf.
        assertEquals(List.of(saved.id), savedIds());
        final OfflineLibraryActivity shelf = (OfflineLibraryActivity)
                InstrumentationRegistry.getInstrumentation().startActivitySync(
                        new Intent(context, OfflineLibraryActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        awaitShelf();
        main(() -> {
            assertTrue(shelf.findViewById(R.id.offline_manage).performClick());
            assertTrue(shelf.findViewById(R.id.offline_delete_all).performClick());
            return null;
        });
        awaitAccessibilityText(context.getResources().getQuantityString(
                R.plurals.offline_delete_all_title, 1, 1), -1);
        final OfflineStore.Entry later = newGeneratedEntry("Generated after confirmation");
        try {
            library.store().copy(later.id, new FileInputStream(source));
            OfflineShelfTestUi.tapVisibleAction(context.getString(R.string.offline_delete_all));
            await(() -> {
                try {
                    return library.store().get(saved.id) == null;
                } catch (final java.io.IOException error) {
                    throw new AssertionError(error);
                }
            });
            assertEquals(List.of(later.id), savedIds());
            assertEquals(OfflineStore.State.READY, library.store().get(later.id).state);
            assertEquals(source.length(), library.store().file(later).length());
            assertTrue(source.isFile());
        } finally {
            library.store().delete(later.id);
        }
    }

    @Test
    public void storageLimitCanBeEditedAndReopenedWithoutDeletingSavedMedia() throws Exception {
        final int originalLimitMb = library.storageLimitMb();
        try {
            final OfflineLibraryActivity shelf = (OfflineLibraryActivity)
                    InstrumentationRegistry.getInstrumentation().startActivitySync(
                            new Intent(context, OfflineLibraryActivity.class)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            awaitShelf();
            final long used = library.store().usedBytes();
            main(() -> {
                shelf.findViewById(R.id.offline_manage).performClick();
                final AlertDialog dialog = openStorageLimitDialog(shelf);
                final EditText input = dialog.findViewById(R.id.offline_storage_limit_input);
                for (final String invalid : List.of("", "0", "-1", "1.5", "2147483648")) {
                    input.setText(invalid);
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                    assertTrue(dialog.isShowing());
                    assertEquals(shelf.getString(R.string.offline_storage_limit_invalid),
                            input.getError().toString());
                    assertEquals(originalLimitMb, library.storageLimitMb());
                }

                input.setText("2000");
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                assertEquals(2_000_000_000L, library.store().limitBytes());
                final TextView visibleSummary = shelf.findViewById(R.id.offline_storage_summary);
                final String expected = used < 1_000_000
                        ? shelf.getString(R.string.offline_small_summary,
                                shelf.getString(R.string.offline_size_kb, used / 1000), 2000)
                        : shelf.getString(R.string.offline_summary, used / 1_000_000.0, 2000);
                assertEquals(expected, visibleSummary.getText().toString());
                return null;
            });
            assertEquals(OfflineStore.State.READY, library.store().get(saved.id).state);
            await(() -> shelf.hasWindowFocus());
            main(() -> {
                final AlertDialog reopened = openStorageLimitDialog(shelf);
                final EditText input = reopened.findViewById(R.id.offline_storage_limit_input);
                assertEquals("2000", input.getText().toString());
                reopened.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                return null;
            });
        } finally {
            library.setStorageLimitMb(originalLimitMb);
        }
    }

    private static AlertDialog openStorageLimitDialog(final OfflineLibraryActivity shelf) {
        shelf.findViewById(R.id.offline_storage_limit_button).performClick();
        final AlertDialog current = storageLimitDialog(shelf);
        assertNotNull(current);
        return current;
    }

    private static AlertDialog storageLimitDialog(final OfflineLibraryActivity shelf) {
        return (AlertDialog) shelf.getSupportFragmentManager().getFragments().stream()
                .filter(OfflineLibraryActivity.StorageLimitDialog.class::isInstance)
                .map(OfflineLibraryActivity.StorageLimitDialog.class::cast)
                .findFirst().map(OfflineLibraryActivity.StorageLimitDialog::getDialog)
                .orElse(null);
    }

    @Test
    public void handleDragWritesOnlyOnDropAndCancelledDragRestoresOrder() throws Exception {
        final OfflineStore.Entry second = newGeneratedEntry("Generated drag saved WAV");
        try {
            try (FileInputStream input = new FileInputStream(source)) {
                library.store().copy(second.id, input);
            }
            InstrumentationRegistry.getInstrumentation().startActivitySync(new Intent(context,
                    OfflineLibraryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            awaitShelf();
            final List<String> before = savedIds();
            final var activeSnapshot = library.queueAll();
            final String activeFirst = activeSnapshot.getItem(0).getUrl();
            movePointerBetweenRows(second.id, saved.id, before, MotionEvent.ACTION_CANCEL);
            assertEquals(before, savedIds());
            await(() -> {
                final RecyclerView list = active(OfflineLibraryActivity.class)
                        .findViewById(R.id.offline_saved_rows);
                final OfflineShelfAdapter adapter = (OfflineShelfAdapter) list.getAdapter();
                for (int i = 0; i < before.size(); i++) {
                    if (adapter.positionOf(before.get(i)) != i) {
                        return false;
                    }
                }
                final View row = list.findViewWithTag(second.id);
                return row != null && row.getTranslationY() == 0;
            });
            movePointerBetweenRows(second.id, saved.id, before, MotionEvent.ACTION_UP);
            await(() -> {
                try {
                    final List<String> ids = savedIds();
                    return ids.indexOf(second.id) + 1 == ids.indexOf(saved.id);
                } catch (final java.io.IOException error) {
                    return false;
                }
            });
            final OfflineStore reopened = new OfflineStore(new File(context.getFilesDir(),
                    "offline"), OfflineStore.DEFAULT_LIMIT);
            assertEquals(savedIds(), reopened.list().stream().map(entry -> entry.id)
                    .collect(Collectors.toList()));
            assertEquals(activeFirst, activeSnapshot.getItem(0).getUrl());
            assertTrue(library.queueAll().isOfflineOnly());
        } finally {
            library.store().delete(second.id);
        }
    }

    @Test
    public void savedPlaybackAccessibilityFollowsMissingFileRetryAndReady() throws Exception {
        InstrumentationRegistry.getInstrumentation().startActivitySync(new Intent(context,
                OfflineLibraryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        awaitShelf();
        awaitPlaybackAvailability(true, R.string.offline_ready);
        assertTrue("only this generated fixture's saved bytes are removed",
                library.store().file(library.store().get(saved.id)).delete());
        assertEquals(OfflineStore.State.FAILED, library.store().get(saved.id).state);
        awaitPlaybackAvailability(false, R.string.offline_failed);
        library.store().prepareRetry(saved.id);
        awaitPlaybackAvailability(false, R.string.offline_copying);
        try (FileInputStream input = new FileInputStream(source)) {
            library.store().copy(saved.id, input);
        }
        awaitPlaybackAvailability(true, R.string.offline_ready);
        assertTrue("the original generated source is retained", source.isFile());
    }

    private void awaitPlaybackAvailability(final boolean playable,
                                           @StringRes final int stateLabel) throws Exception {
        await(() -> {
            final OfflineLibraryActivity shelf = active(OfflineLibraryActivity.class);
            final View row = shelf == null ? null : shelf.findViewById(R.id.offline_saved_rows)
                    .findViewWithTag(saved.id);
            if (row == null) {
                return false;
            }
            final TextView details = row.findViewById(R.id.itemAdditionalDetails);
            final int kindLabel = stateLabel == R.string.offline_ready
                    ? R.string.offline_audio_play : R.string.offline_audio_copy;
            final View root = row.findViewById(R.id.itemRoot);
            final String visible = details.getText().toString();
            final int primary = playable ? kindLabel : stateLabel == R.string.offline_failed
                    ? R.string.offline_failed_short : stateLabel;
            if (!visible.startsWith(shelf.getString(primary))
                    || !root.getContentDescription().toString().contains(shelf.getString(kindLabel)
                    + " · " + shelf.getString(stateLabel))) {
                return false;
            }
            final AccessibilityNodeInfo node = root.createAccessibilityNodeInfo();
            try {
                final boolean offersPlay = node.getActionList().stream().anyMatch(action ->
                        action.getId() == AccessibilityNodeInfo.ACTION_CLICK);
                return root.isClickable() == playable && offersPlay == playable;
            } finally {
                node.recycle();
            }
        });
        main(() -> {
            final View row = active(OfflineLibraryActivity.class)
                    .findViewById(R.id.offline_saved_rows).findViewWithTag(saved.id);
            final View root = row.findViewById(R.id.itemRoot);
            assertTrue("unavailable rows remain readable", root.isFocusable());
            assertTrue("long-click management remains available", root.isLongClickable());
            assertTrue(root.isEnabled());
            assertTrue(row.findViewById(R.id.itemHandle).isEnabled());
            assertTrue(row.findViewById(R.id.offline_item_menu).isEnabled());
            return null;
        });
    }

    private List<String> savedIds() throws java.io.IOException {
        return library.store().list().stream().map(entry -> entry.id).collect(Collectors.toList());
    }

    private void movePointerBetweenRows(final String fromId, final String toId,
                                        final List<String> before, final int terminal)
            throws Exception {
        main(() -> {
            final RecyclerView list = active(OfflineLibraryActivity.class)
                    .findViewById(R.id.offline_saved_rows);
            final OfflineShelfAdapter adapter = (OfflineShelfAdapter) list.getAdapter();
            assertTrue("each gesture starts with the source below its destination",
                    adapter.positionOf(fromId) > adapter.positionOf(toId));
            list.scrollToPosition(adapter.positionOf(fromId));
            return null;
        });
        awaitDragReady(fromId, toId);
        final CountDownLatch drawn = new CountDownLatch(1);
        main(() -> {
            final RecyclerView list = active(OfflineLibraryActivity.class)
                    .findViewById(R.id.offline_saved_rows);
            // The recovery touch guard clears in draw-over, after clearView enables controls.
            list.invalidate();
            list.postOnAnimation(() -> list.postOnAnimation(drawn::countDown));
            return null;
        });
        assertTrue("shelf recovery frame did not draw", drawn.await(10, TimeUnit.SECONDS));
        awaitDragReady(fromId, toId);
        final Rect from = trackRect(fromId, R.id.itemHandle);
        // ItemTouchHelper requires the dragged top to cross the target top, not just align.
        final float destinationY = main(() -> {
            final RecyclerView list = active(OfflineLibraryActivity.class)
                    .findViewById(R.id.offline_saved_rows);
            return from.centerY() + list.findViewWithTag(toId).getTop()
                    - list.findViewWithTag(fromId).getTop()
                    - 16 * context.getResources().getDisplayMetrics().density;
        });
        final long start = SystemClock.uptimeMillis();
        sendPointer(start, MotionEvent.ACTION_DOWN, from.centerX(), from.centerY());
        boolean ended = false;
        try {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertFalse("touching the handle must start drag and disable Play all", main(() ->
                    active(OfflineLibraryActivity.class).findViewById(R.id.offline_play_all)
                            .isEnabled()));
            for (int step = 1; step <= 12; step++) {
                SystemClock.sleep(20);
                sendPointer(start, MotionEvent.ACTION_MOVE, from.centerX(),
                        from.centerY() + (destinationY - from.centerY()) * step / 12.0f);
            }
            final long deadline = SystemClock.uptimeMillis() + 10000;
            boolean previewMoved;
            do {
                // ItemTouchHelper skips move detection while a layout is requested. Keep the
                // pointer active so a MOVE after that layout can perform the same hit test.
                sendPointer(start, MotionEvent.ACTION_MOVE, from.centerX(), destinationY);
                previewMoved = main(() -> {
                    final RecyclerView list = active(OfflineLibraryActivity.class)
                            .findViewById(R.id.offline_saved_rows);
                    final OfflineShelfAdapter adapter = (OfflineShelfAdapter) list.getAdapter();
                    return adapter.positionOf(fromId) < adapter.positionOf(toId);
                });
                if (!previewMoved) {
                    SystemClock.sleep(20);
                }
            } while (!previewMoved && SystemClock.uptimeMillis() < deadline);
            if (!previewMoved) {
                final String geometry = main(() -> {
                    final RecyclerView list = active(OfflineLibraryActivity.class)
                            .findViewById(R.id.offline_saved_rows);
                    final View sourceRow = list.findViewWithTag(fromId);
                    final View targetRow = list.findViewWithTag(toId);
                    return " sourceTop=" + (sourceRow == null ? "missing" : sourceRow.getTop())
                            + " targetTop=" + (targetRow == null ? "missing" : targetRow.getTop())
                            + " translation=" + (sourceRow == null
                                    ? "missing" : sourceRow.getTranslationY())
                            + " layout=" + list.isLayoutRequested()
                            + " computing=" + list.isComputingLayout();
                });
                assertTrue("active drag did not preview the requested order" + geometry,
                        previewMoved);
            }
            assertEquals("drag preview must not persist", before, savedIds());
            sendPointer(start, terminal, from.centerX(), destinationY);
            ended = true;
        } finally {
            if (!ended) {
                // A failed gesture must not leave the injected pointer active for later tests.
                sendPointer(start, MotionEvent.ACTION_CANCEL, from.centerX(), destinationY);
            }
        }
    }

    private void awaitDragReady(final String fromId, final String toId) throws Exception {
        await(() -> {
            final OfflineLibraryActivity shelf = active(OfflineLibraryActivity.class);
            final RecyclerView list = shelf.findViewById(R.id.offline_saved_rows);
            final View from = list.findViewWithTag(fromId);
            final View to = list.findViewWithTag(toId);
            final Rect fromVisible = new Rect();
            final Rect toVisible = new Rect();
            // Cancellation restores adapter order before recovery/layout animations finish.
            return from != null && to != null
                    && from.getGlobalVisibleRect(fromVisible) && to.getGlobalVisibleRect(toVisible)
                    && fromVisible.height() == from.getHeight()
                    && toVisible.height() == to.getHeight()
                    && fromVisible.width() == from.getWidth()
                    && toVisible.width() == to.getWidth()
                    && from.getTranslationY() == 0
                    && to.getTranslationY() == 0 && !list.isLayoutRequested()
                    && !list.isComputingLayout()
                    && (list.getItemAnimator() == null || !list.getItemAnimator().isRunning())
                    && shelf.findViewById(R.id.offline_select).isEnabled()
                    && shelf.findViewById(R.id.offline_play_all).isEnabled();
        });
    }

    private Rect trackRect(final String entryId, final int viewId) throws Exception {
        return main(() -> {
            final View row = active(OfflineLibraryActivity.class)
                    .findViewById(R.id.offline_saved_rows).findViewWithTag(entryId);
            final Rect rect = new Rect();
            assertTrue(row.findViewById(viewId).getGlobalVisibleRect(rect));
            return rect;
        });
    }

    private void sendPointer(final long start, final int action, final float x, final float y) {
        final MotionEvent event = MotionEvent.obtain(start, SystemClock.uptimeMillis(),
                action, x, y, 0);
        InstrumentationRegistry.getInstrumentation().sendPointerSync(event);
        event.recycle();
    }

    @Test
    public void currentRowHighlightUsesLocalIdentityInsteadOfDuplicateTitles() throws Exception {
        final OfflineStore.Entry duplicate = newGeneratedEntry(saved.title);
        try {
            try (FileInputStream input = new FileInputStream(source)) {
                library.store().copy(duplicate.id, input);
            }
            InstrumentationRegistry.getInstrumentation().startActivitySync(new Intent(context,
                    OfflineLibraryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            awaitShelf();
            main(() -> {
                final RecyclerView list = active(OfflineLibraryActivity.class)
                        .findViewById(R.id.offline_saved_rows);
                final OfflineShelfAdapter adapter = (OfflineShelfAdapter) list.getAdapter();
                final OfflineShelfAdapter.Holder holder = adapter.onCreateViewHolder(list, 0);
                adapter.setCurrentUrl(saved.localUrl());
                adapter.onBindViewHolder(holder, adapter.positionOf(saved.id));
                assertTrue(holder.itemView.findViewById(R.id.itemRoot).isSelected());
                adapter.onBindViewHolder(holder, adapter.positionOf(duplicate.id));
                assertTrue(!holder.itemView.findViewById(R.id.itemRoot).isSelected());
                adapter.setCurrentUrl("https://example.invalid/online");
                adapter.onBindViewHolder(holder, adapter.positionOf(saved.id));
                assertTrue(!holder.itemView.findViewById(R.id.itemRoot).isSelected());
                return null;
            });
        } finally {
            library.store().delete(duplicate.id);
        }
    }

    @Test
    public void oversizedLocalImportShowsCapacityFeedbackAndKeepsExistingSave() throws Exception {
        assertOversizedImportFeedback(false, false);
    }

    @Test
    public void oversizedImportFeedbackSurvivesActivityRecreation() throws Exception {
        assertOversizedImportFeedback(true, false);
    }

    @Test
    public void pendingOversizedImportSurvivesActivityRecreation() throws Exception {
        assertOversizedImportFeedback(false, true);
    }

    @Test
    public void retainedImportCopiesGeneratedBytesOnceAcrossRecreation() throws Exception {
        final File extra = newGeneratedSource();
        final var previousIoHandler = RxJavaPlugins.getIoSchedulerHandler();
        final TestScheduler deferredIo = new TestScheduler();
        final AtomicInteger executions = new AtomicInteger();
        final OfflineStore.Entry[] imported = new OfflineStore.Entry[1];
        try {
            InstrumentationRegistry.getInstrumentation().startActivitySync(new Intent(context,
                    OfflineLibraryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            awaitShelf();
            final int entriesBefore = library.store().list().size();
            RxJavaPlugins.setIoSchedulerHandler(ignored -> deferredIo);
            main(() -> {
                final OfflineImportState state = new ViewModelProvider(
                        active(OfflineLibraryActivity.class)).get(OfflineImportState.class);
                state.start(() -> {
                    executions.incrementAndGet();
                    imported[0] = library.importUri(Uri.fromFile(extra),
                            "Generated retained import WAV", "", 0, "audio/wav");
                    return imported[0];
                });
                return null;
            });
            recreateShelf();
            deferredIo.triggerActions();
            await(() -> {
                try {
                    return imported[0] != null && library.store().get(imported[0].id).state
                            == OfflineStore.State.READY;
                } catch (final java.io.IOException error) {
                    return false;
                }
            });
            recreateShelf();
            deferredIo.triggerActions();
            assertEquals("recreation must not execute the import again", 1, executions.get());
            assertEquals(entriesBefore + 1, library.store().list().size());
            final byte[] originalBytes = new byte[(int) extra.length()];
            final byte[] copiedBytes = new byte[originalBytes.length];
            try (DataInputStream original = new DataInputStream(new FileInputStream(extra));
                 DataInputStream copy = new DataInputStream(
                         new FileInputStream(library.store().file(imported[0])))) {
                original.readFully(originalBytes);
                copy.readFully(copiedBytes);
                assertEquals(-1, copy.read());
                assertArrayEquals(originalBytes, copiedBytes);
            }
            assertEquals(OfflineStore.State.READY, library.store().get(saved.id).state);
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(previousIoHandler);
            if (imported[0] != null) {
                library.store().delete(imported[0].id);
            }
        }
    }

    private void assertOversizedImportFeedback(final boolean recreate,
                                                final boolean recreatePending) throws Exception {
        final File oversized = File.createTempFile("offline-capacity-", ".wav",
                context.getCacheDir());
        final var previousIoHandler = RxJavaPlugins.getIoSchedulerHandler();
        final TestScheduler deferredIo = new TestScheduler();
        try {
            try (RandomAccessFile file = new RandomAccessFile(oversized, "rw")) {
                file.setLength(OfflineStore.DEFAULT_LIMIT + 1);
            }
            final int entriesBefore = library.store().list().size();
            if (recreatePending) {
                // Hold real import work until the original Activity has been destroyed.
                RxJavaPlugins.setIoSchedulerHandler(ignored -> deferredIo);
            }
            InstrumentationRegistry.getInstrumentation().startActivitySync(
                    new Intent(context, OfflineLibraryActivity.class)
                            .setData(Uri.fromFile(oversized))
                            .putExtra("title", "Generated oversized WAV")
                            .putExtra("mime", "audio/wav")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            if (recreatePending) {
                recreateShelf();
                deferredIo.triggerActions();
            }
            final int dialogWindow = awaitAccessibilityText(
                    context.getString(R.string.offline_storage_full), -1);
            if (recreate) {
                recreateShelf();
                awaitAccessibilityText(context.getString(R.string.offline_storage_full),
                        dialogWindow);
            }
            assertEquals(entriesBefore, library.store().list().size());
            assertEquals(OfflineStore.State.READY, library.store().get(saved.id).state);
            assertTrue(library.store().file(saved).isFile());
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(previousIoHandler);
            oversized.delete();
        }
    }

    private void recreateShelf() throws Exception {
        final OfflineLibraryActivity previous = main(() -> active(OfflineLibraryActivity.class));
        main(() -> {
            previous.recreate();
            return null;
        });
        await(() -> active(OfflineLibraryActivity.class) != null
                && active(OfflineLibraryActivity.class) != previous);
    }

    private OfflineStore.Entry newGeneratedEntry(final String title) throws Exception {
        final File extra = newGeneratedSource();
        return library.store().create(title, "", 0, Uri.fromFile(extra).toString(), "audio/wav");
    }

    private File newGeneratedSource() throws Exception {
        final File extra = File.createTempFile("offline-distinct-", ".wav", context.getCacheDir());
        additionalSources.add(extra);
        try (FileInputStream input = new FileInputStream(source);
             FileOutputStream output = new FileOutputStream(extra)) {
            final byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
        }
        return extra;
    }

    private boolean offlineSelectorVisible() {
        final MainActivity activity = active(MainActivity.class);
        if (activity == null) {
            return false;
        }
        final androidx.fragment.app.Fragment fragment = activity.getSupportFragmentManager()
                .findFragmentByTag("offline_access_selector");
        if (fragment == null || fragment.getView() == null) {
            return false;
        }
        final View view = fragment.getView();
        final Toolbar toolbar = view.findViewById(R.id.toolbar);
        return toolbar.isShown() && context.getString(R.string.offline_save)
                .contentEquals(toolbar.getTitle())
                && context.getString(R.string.offline_save)
                .contentEquals(toolbar.getMenu().findItem(R.id.okay).getTitle())
                && !view.findViewById(R.id.subtitle_button).isShown();
    }

    private void launchMain() throws Exception {
        final boolean permissionPrompt = Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
                && !App.getInstance().getNotificationsRequested();
        final android.app.UiAutomation automation = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation();
        final AccessibilityServiceInfo info = automation.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(info);
        InstrumentationRegistry.getInstrumentation().startActivitySync(new Intent(context,
                MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        if (permissionPrompt) {
            final long deadline = SystemClock.uptimeMillis() + 10000;
            boolean denied = false;
            while (!denied && SystemClock.uptimeMillis() < deadline) {
                final AccessibilityNodeInfo root = automation.getRootInActiveWindow();
                if (root != null) {
                    final List<AccessibilityNodeInfo> nodes = root
                            .findAccessibilityNodeInfosByViewId(root.getPackageName()
                                    + ":id/permission_deny_button");
                    for (final AccessibilityNodeInfo node : nodes) {
                        if (node.isVisibleToUser()) {
                            denied |= node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                        }
                        node.recycle();
                    }
                    root.recycle();
                }
                SystemClock.sleep(50);
            }
            assertTrue("notification prompt was not dismissed", denied);
        }
        await(() -> active(MainActivity.class) != null
                && active(MainActivity.class).hasWindowFocus());
    }

    private void awaitShelf() throws Exception {
        awaitShelf(saved.title);
    }

    private void awaitShelf(final String expectedTitle) throws Exception {
        await(() -> {
            final OfflineLibraryActivity shelf = active(OfflineLibraryActivity.class);
            if (shelf == null || !shelf.hasWindowFocus()) {
                return false;
            }
            final TextView summary = shelf.findViewById(R.id.offline_storage_summary);
            final ArrayList<View> matches = new ArrayList<>();
            shelf.findViewById(R.id.offline_saved_rows).findViewsWithText(matches, expectedTitle,
                    View.FIND_VIEWS_WITH_TEXT);
            if (matches.isEmpty()) {
                return false;
            }
            final View title = matches.get(0);
            title.requestRectangleOnScreen(new Rect(0, 0, title.getWidth(),
                    title.getHeight()), true);
            final Rect visible = new Rect();
            return !summary.isShown() && summary.getText().toString().contains("500")
                    && title.isShown() && title.getHeight() > 0
                    && title.getGlobalVisibleRect(visible)
                    && visible.height() == title.getHeight();
        });
    }

    private void tapText(final int stringId, final int rootId) throws Exception {
        final Rect[] screen = new Rect[1];
        await(() -> {
            final MainActivity activity = active(MainActivity.class);
            final View root = activity == null ? null : activity.findViewById(rootId);
            if (root == null || !root.isShown() || root.isLayoutRequested()
                    || !((DrawerLayout) root.getParent()).isDrawerOpen(root)) {
                return false;
            }
            final ArrayList<View> matches = new ArrayList<>();
            root.findViewsWithText(matches, context.getString(stringId), View.FIND_VIEWS_WITH_TEXT);
            for (final View view : matches) {
                view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(),
                        view.getHeight()), true);
                final Rect visible = new Rect();
                if (view.isShown() && view.getGlobalVisibleRect(visible)
                        && visible.height() == view.getHeight() && view.getWidth() > 0
                        && visible.width() == view.getWidth()) {
                    final int[] location = new int[2];
                    view.getLocationOnScreen(location);
                    screen[0] = new Rect(location[0], location[1], location[0] + view.getWidth(),
                            location[1] + view.getHeight());
                    return true;
                }
            }
            return false;
        });
        final long start = SystemClock.uptimeMillis();
        for (final int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            final MotionEvent event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    screen[0].centerX(), screen[0].centerY(), 0);
            InstrumentationRegistry.getInstrumentation().sendPointerSync(event);
            event.recycle();
        }
    }

    private int awaitAccessibilityText(final String text, final int previousWindow) {
        final long deadline = SystemClock.uptimeMillis() + 10000;
        while (SystemClock.uptimeMillis() < deadline) {
            final AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation().getRootInActiveWindow();
            boolean found = false;
            int windowId = -1;
            if (root != null) {
                windowId = root.getWindowId();
                for (final AccessibilityNodeInfo node
                        : root.findAccessibilityNodeInfosByText(text)) {
                    found |= windowId != previousWindow && node.isVisibleToUser()
                            && node.getText() != null
                            && text.contentEquals(node.getText());
                    node.recycle();
                }
                root.recycle();
            }
            if (found) {
                return windowId;
            }
            SystemClock.sleep(50);
        }
        assertTrue("capacity feedback did not appear", false);
        return -1;
    }

    private static <T extends Activity> T active(final Class<T> type) {
        for (final Activity activity : ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)) {
            if (type.isInstance(activity)) {
                return type.cast(activity);
            }
        }
        return null;
    }

    private static void await(final BooleanSupplier condition) throws Exception {
        final long deadline = SystemClock.uptimeMillis() + 10000;
        do {
            if (main(condition::getAsBoolean)) {
                return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        assertTrue("offline UI condition timed out", main(condition::getAsBoolean));
    }

    private static <T> T main(final Supplier<T> action) throws Exception {
        final FutureTask<T> task = new FutureTask<>(action::get);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        return task.get();
    }
}
