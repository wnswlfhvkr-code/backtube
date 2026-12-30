package org.schabi.newpipe.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import android.widget.EditText;
import android.text.InputType;
import android.text.method.TextKeyListener;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;

import androidx.appcompat.app.AlertDialog;

import org.schabi.newpipe.player.helper.SleepTimerDialog;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.material.bottomsheet.BottomSheetBehavior;

import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.R;
import org.schabi.newpipe.fragments.detail.VideoDetailFragment;
import org.schabi.newpipe.player.ui.PopupPlayerUi;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** UI operations shared by local playback regression scenarios. */
public final class PlaybackTestUi {
    private PlaybackTestUi() {
    }

    static void withPopupPermission(final Context context, final Player player,
                                    final SavedPlaybackTestSupport.ThrowingRunnable action)
            throws Exception {
        // Disposable emulator setup only. Restore the exact app-op mode even on assertion failure;
        // system auto-rotation and the user's orientation preference are never changed.
        final String operation = "appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW ";
        final String existing = shell("appops get " + context.getPackageName()
                + " SYSTEM_ALERT_WINDOW");
        final Matcher mode = Pattern.compile("SYSTEM_ALERT_WINDOW: ([a-z_]+)").matcher(existing);
        final String originalMode = mode.find() ? mode.group(1) : "default";
        try {
            shell(operation + "allow");
            assertTrue(android.provider.Settings.canDrawOverlays(context));
            action.run();
        } finally {
            // A failed expansion may leave an overlay attached. Remove it before revoking access.
            try {
                runOnMain(() -> player.UIs().destroyAll(PopupPlayerUi.class));
            } finally {
                shell(operation + originalMode);
            }
        }
    }

    private static String shell(final String command) throws Exception {
        try (ParcelFileDescriptor descriptor = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().executeShellCommand(command);
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            final byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    static void swipe(final View view, final float dx, final float dy,
                      final boolean cancel) {
        final long start = SystemClock.uptimeMillis();
        final float density = view.getResources().getDisplayMetrics().density;
        final float x = view.getWidth() / 2f;
        final float y = view.getHeight() / 2f;
        for (int i = 0; i <= 8; i++) {
            final int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 8
                    ? (cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP)
                    : MotionEvent.ACTION_MOVE;
            final MotionEvent event = MotionEvent.obtain(start, start + i * 30L, action,
                    x + dx * density * i / 8f, y + dy * density * i / 8f, 0);
            view.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    static void clickAccessibilityText(final String text) {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        SystemClock.sleep(300);
        for (int attempt = 0; attempt < 12; attempt++) {
            final AccessibilityNodeInfo visible = findNodeByText(text);
            if (visible != null) {
                visible.recycle();
                break;
            }
            final AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                    .getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                // A missing node may mean accessibility has not published the dialog yet.
                // Never scroll the detail screen underneath it. Search a list from its
                // start first, so a stale lookup cannot strand an early option above us.
                scrollList(root, attempt < 3
                        ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                root.recycle();
            }
            SystemClock.sleep(300);
        }
        // Wait for native ListView scrolling to settle before reading touch coordinates.
        SystemClock.sleep(800);
        final AccessibilityNodeInfo node = findNodeByText(text);
        assertTrue("missing accessibility text: " + text, node != null);
        final Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        node.recycle();
        assertFalse("empty accessibility bounds: " + text, bounds.isEmpty());
        tap(bounds.centerX(), bounds.centerY());
    }

    static void tapCenter(final View view) {
        final int[] xy = new int[2];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            view.getLocationOnScreen(xy);
            xy[0] += view.getWidth() / 2;
            xy[1] += view.getHeight() / 2;
        });
        tap(xy[0], xy[1]);
    }

    private static void tap(final int x, final int y) {
        final long now = SystemClock.uptimeMillis();
        final MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                x, y, 0);
        final MotionEvent up = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP,
                x, y, 0);
        try {
            InstrumentationRegistry.getInstrumentation().sendPointerSync(down);
            InstrumentationRegistry.getInstrumentation().sendPointerSync(up);
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    static AccessibilityNodeInfo findNodeByText(final String text) {
        final AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().getRootInActiveWindow();
        if (root == null) {
            return null;
        }
        final List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(text);
        root.recycle();
        AccessibilityNodeInfo match = null;
        for (final AccessibilityNodeInfo node : nodes) {
            if (match == null && node.isVisibleToUser() && fullyVisibleInList(node)
                    && text.equalsIgnoreCase(String.valueOf(node.getText()))) {
                match = node;
            } else {
                node.recycle();
            }
        }
        return match;
    }

    private static boolean fullyVisibleInList(final AccessibilityNodeInfo node) {
        final Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        AccessibilityNodeInfo parent = node.getParent();
        while (parent != null) {
            if (parent.isScrollable()) {
                final Rect viewport = new Rect();
                parent.getBoundsInScreen(viewport);
                parent.recycle();
                return viewport.contains(bounds);
            }
            final AccessibilityNodeInfo next = parent.getParent();
            parent.recycle();
            parent = next;
        }
        return true;
    }

    private static boolean scrollList(final AccessibilityNodeInfo node, final int action) {
        if ("android.widget.ListView".equals(String.valueOf(node.getClassName()))
                && node.isScrollable() && node.performAction(action)) {
            return true;
        }
        for (int index = 0; index < node.getChildCount(); index++) {
            final AccessibilityNodeInfo child = node.getChild(index);
            if (child != null) {
                final boolean scrolled = scrollList(child, action);
                child.recycle();
                if (scrolled) {
                    return true;
                }
            }
        }
        return false;
    }

    static void exerciseVisibleDetailTimer(final Context context, final Player player,
                                          final Supplier<MainActivity> activity)
            throws IOException {
        tapDetailTimer(activity);
        clickAccessibilityText(context.getString(R.string.personal_sleep_timer_minutes, 15));
        awaitUi(() -> player.getSleepTimerRemainingMillis() > 14 * 60_000L,
                "15 minute selection did not set the timer");
        assertEquals(context.getString(R.string.personal_sleep_timer_remaining, 15),
                readOnMain(() -> ((TextView) activity.get().findViewById(
                        R.id.detail_controls_sleep_timer)).getText().toString()));
        assertFalse("setting a timer resumed paused playback", readOnMain(player::isPlaying));
        exerciseCustomDuration(context, player, activity);
        captureDetailTimer(context, activity, "backtube-detail-timer-generated.png");
        for (final boolean playing : new boolean[]{false, true}) {
            runOnMain(() -> {
                if (playing) {
                    player.play();
                } else {
                    player.pause();
                }
            });
            awaitUi(() -> player.isPlaying() == playing, "playback state did not settle");
            tapDetailTimer(activity);
            clickAccessibilityText(context.getString(R.string.personal_sleep_timer_custom));
            clickAccessibilityText(context.getString(R.string.cancel));
            assertEquals("dialog cancellation changed playback", playing,
                    (boolean) readOnMain(player::isPlaying));
            assertTrue(readOnMain(() -> player.getSleepTimerRemainingMillis() > 14 * 60_000L));
        }
        tapDetailTimer(activity);
        clickAccessibilityText(context.getString(R.string.personal_sleep_timer_extend));
        awaitUi(() -> player.getSleepTimerRemainingMillis() > 29 * 60_000L,
                "extend selection did not add 15 minutes");
        runOnMain(player::pause);
        tapDetailTimer(activity);
        runOnMain(() -> activity.get().setRequestedOrientation(
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        awaitUi(() -> activity.get() != null && activity.get().getResources()
                .getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE,
                "detail screen did not rotate");
        revealDetailTimer(activity);
        assertNull("old timer dialog survived rotation", findNodeByText(
                context.getString(R.string.personal_sleep_timer_minutes, 15)));
        assertTrue(readOnMain(() -> player.getSleepTimerRemainingMillis() > 29 * 60_000L));
        captureDetailTimer(context, activity, "backtube-detail-timer-generated-landscape.png");
        tapDetailTimer(activity);
        clickAccessibilityText(context.getString(R.string.personal_sleep_timer_cancel_timer));
        awaitUi(() -> player.getSleepTimerRemainingMillis() == 0,
                "cancel selection did not stop the timer");
        assertFalse("cancelling timer resumed playback", readOnMain(player::isPlaying));
    }

    private static void exerciseCustomDuration(final Context context, final Player player,
                                                final Supplier<MainActivity> activity) {
        final SleepTimerDialog controls = readOnMain(() -> {
            final SleepTimerDialog timer = new SleepTimerDialog(activity.get(), player, () -> { });
            timer.show();
            final AlertDialog choices = timerDialog(timer);
            assertEquals(context.getString(R.string.personal_sleep_timer_custom),
                    choices.getListView().getAdapter().getItem(0));
            final int[] presets = {15, 30, 60, 90, 120};
            for (int i = 0; i < presets.length; i++) {
                assertEquals(context.getString(R.string.personal_sleep_timer_minutes, presets[i]),
                        choices.getListView().getAdapter().getItem(i + 1));
            }
            choices.getListView().performItemClick(null, 0, 0);
            return timer;
        });
        try {
            final AlertDialog custom = readOnMain(() -> timerDialog(controls));
            runOnMain(() -> {
                final EditText hours = custom.findViewById(R.id.timer_duration_hours);
                final EditText minutes = custom.findViewById(R.id.timer_duration_minutes);
                assertEquals(InputType.TYPE_CLASS_NUMBER, hours.getInputType());
                assertEquals(InputType.TYPE_CLASS_NUMBER, minutes.getInputType());
                assertTrue(hours.getKeyListener() instanceof TextKeyListener);
                assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
                        custom.getWindow().getAttributes().softInputMode
                                & WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST);
                for (final String invalid : new String[]{"-1", "1a", "100",
                        "99999999999999999999999999"}) {
                    hours.setText("");
                    minutes.getText().replace(0, minutes.length(), invalid);
                    assertEquals("raw invalid paste must not become a valid value", invalid,
                            minutes.getText().toString());
                    custom.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                    assertTrue(custom.isShowing());
                    assertTrue(player.getSleepTimerRemainingMillis() > 14 * 60_000L);
                    assertTrue(player.getSleepTimerRemainingMillis() <= 15 * 60_000L);
                }
                hours.setText("");
                minutes.setText("30");
                hours.requestFocus();
                ((InputMethodManager) activity.get().getSystemService(Context.INPUT_METHOD_SERVICE))
                        .showSoftInput(hours, InputMethodManager.SHOW_IMPLICIT);
            });
            awaitUi(() -> {
                final View apply = custom.getButton(AlertDialog.BUTTON_POSITIVE);
                final Rect visibleFrame = new Rect();
                final Rect button = new Rect();
                custom.getWindow().getDecorView().getWindowVisibleDisplayFrame(visibleFrame);
                return apply.getGlobalVisibleRect(button) && visibleFrame.contains(button);
            }, "timer apply button is obscured while editing the duration");
            runOnMain(() -> custom.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
            assertTrue(readOnMain(() -> player.getSleepTimerRemainingMillis() > 29 * 60_000L));
            assertFalse(readOnMain(custom::isShowing));
        } finally {
            runOnMain(() -> {
                controls.dismiss();
                player.setSleepTimer(15 * 60_000L);
            });
        }
    }

    private static AlertDialog timerDialog(final SleepTimerDialog controls) {
        try {
            final var field = SleepTimerDialog.class.getDeclaredField("currentDialog");
            field.setAccessible(true);
            return (AlertDialog) field.get(controls);
        } catch (final ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static void tapDetailTimer(final Supplier<MainActivity> activity) {
        final var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        final Rect bounds = revealDetailTimer(activity);
        final AccessibilityNodeInfo previous = automation.getRootInActiveWindow();
        final int previousWindow = previous == null ? -1 : previous.getWindowId();
        if (previous != null) {
            previous.recycle();
        }
        final long now = SystemClock.uptimeMillis();
        final MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN,
                bounds.centerX(), bounds.centerY(), 0);
        final MotionEvent up = MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP,
                bounds.centerX(), bounds.centerY(), 0);
        try {
            InstrumentationRegistry.getInstrumentation().sendPointerSync(down);
            InstrumentationRegistry.getInstrumentation().sendPointerSync(up);
        } finally {
            down.recycle();
            up.recycle();
        }
        final String title = readOnMain(
                () -> activity.get().getString(R.string.personal_sleep_timer_title));
        final long deadline = SystemClock.uptimeMillis() + 8000;
        boolean opened = false;
        do {
            final AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            if (root != null) {
                final List<AccessibilityNodeInfo> titles = root
                        .findAccessibilityNodeInfosByText(title);
                opened = root.getWindowId() != previousWindow && titles.stream().anyMatch(
                        node -> node.isVisibleToUser()
                                && title.equals(String.valueOf(node.getText())));
                titles.forEach(AccessibilityNodeInfo::recycle);
                root.recycle();
            }
            if (!opened) {
                SystemClock.sleep(50);
            }
        } while (!opened && SystemClock.uptimeMillis() < deadline);
        assertTrue("real timer tap did not open the timer dialog window", opened);
    }

    private static void captureDetailTimer(final Context context,
                                          final Supplier<MainActivity> activity,
                                          final String name) throws IOException {
        // Rotation/layout can move the scroll position while the screenshot's settling delay
        // runs. Require the timer in the viewport at capture time, after that delay.
        captureScreen(context, name, () -> revealDetailTimer(activity));
    }

    private static Rect revealDetailTimer(final Supplier<MainActivity> activity) {
        final long deadline = SystemClock.uptimeMillis() + 8000;
        do {
            readOnMain(() -> detailTimerBounds(activity.get(), true));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            final Rect settled = readOnMain(() -> detailTimerBounds(activity.get(), false));
            if (settled != null) {
                return settled;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("detail timer was not visible after layout settled");
    }

    private static Rect detailTimerBounds(final MainActivity activity, final boolean scroll) {
        if (activity == null) {
            return null;
        }
        final androidx.fragment.app.Fragment fragment = activity.getSupportFragmentManager()
                .findFragmentById(R.id.fragment_player_holder);
        if (!(fragment instanceof VideoDetailFragment) || !fragment.isResumed()) {
            return null;
        }
        assertFalse("generated detail fixture displayed an extraction error",
                ((VideoDetailFragment) fragment).isErrorPanelVisible());
        final View root = fragment.getView();
        if (root == null || BottomSheetBehavior.from(activity.findViewById(
                R.id.fragment_player_holder)).getState() != BottomSheetBehavior.STATE_EXPANDED) {
            return null;
        }
        assertFalse("detail error panel is visible", root.findViewById(R.id.error_panel).isShown());
        final View timer = root.findViewById(R.id.detail_controls_sleep_timer);
        if (!root.findViewById(R.id.detail_content_root_hiding).isShown()
                || root.findViewById(R.id.loading_progress_bar).isShown()
                || !timer.isShown() || !timer.isEnabled()
                || timer.getWidth() == 0 || timer.getHeight() == 0) {
            return null;
        }
        if (scroll) {
            timer.requestRectangleOnScreen(
                    new Rect(0, 0, timer.getWidth(), timer.getHeight()), true);
        }
        final Rect visible = new Rect();
        final Rect viewport = new Rect();
        if (!timer.getGlobalVisibleRect(visible)
                || visible.width() != timer.getWidth() || visible.height() != timer.getHeight()
                || !root.findViewById(R.id.detail_main_content).getGlobalVisibleRect(viewport)
                || !viewport.contains(visible)) {
            return null;
        }
        final int[] position = new int[2];
        timer.getLocationOnScreen(position);
        final Rect screenBounds = new Rect(position[0], position[1],
                position[0] + timer.getWidth(), position[1] + timer.getHeight());
        final Rect window = new Rect();
        activity.getWindow().getDecorView().getWindowVisibleDisplayFrame(window);
        return window.contains(screenBounds) ? screenBounds : null;
    }

    private static void awaitUi(final BooleanSupplier condition, final String message) {
        final long deadline = SystemClock.uptimeMillis() + 8000;
        do {
            if (readOnMain(condition::getAsBoolean)) {
                return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        assertTrue(message, readOnMain(condition::getAsBoolean));
    }

    private static void runOnMain(final Runnable action) {
        readOnMain(() -> {
            action.run();
            return null;
        });
    }

    private static <T> T readOnMain(final Supplier<T> action) {
        final FutureTask<T> task = new FutureTask<>(action::get);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        try {
            return task.get();
        } catch (final InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        } catch (final ExecutionException exception) {
            throw new AssertionError(exception.getCause());
        }
    }

    public static void captureScreen(final Context context, final String name) throws IOException {
        captureScreen(context, name, null);
    }

    private static void captureScreen(final Context context, final String name,
                                      final Supplier<Rect> requiredBounds) throws IOException {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        // Surface rotation/dialog animations can outlive the activity's idle queue.
        SystemClock.sleep(800);
        final Rect visibleBeforeCapture = requiredBounds == null ? null : requiredBounds.get();
        final Bitmap screenshot = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().takeScreenshot();
        assertTrue("could not capture screen", screenshot != null);
        if (visibleBeforeCapture != null) {
            assertTrue("timer was outside the screenshot at capture time",
                    new Rect(0, 0, screenshot.getWidth(), screenshot.getHeight())
                            .contains(visibleBeforeCapture));
        }
        final File externalFiles = context.getExternalFilesDir(null);
        assertTrue("external files directory was unavailable", externalFiles != null);
        final File directory = new File(externalFiles, "personal-playback-test");
        assertTrue("could not create screenshot directory",
                directory.exists() || directory.mkdirs());
        final File output = new File(directory, name);
        try (FileOutputStream stream = new FileOutputStream(output)) {
            assertTrue("could not write screenshot", screenshot.compress(
                    Bitmap.CompressFormat.PNG, 100, stream));
        } finally {
            screenshot.recycle();
        }
        assertTrue("screenshot was empty", output.length() > 0);
    }

}
