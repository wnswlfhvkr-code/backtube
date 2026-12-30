package org.schabi.newpipe.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.callOnMain;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.runOnMain;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.waitFor;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.KeyEvent;

import androidx.preference.PreferenceManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.R;
import org.schabi.newpipe.RouterActivity;
import org.schabi.newpipe.player.SavedPlaybackTestSupport.RejectNetwork;

/** The Android 11+ popup explanation needs a live window. Never grant permission here. */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
public final class PopupPermissionDeviceTest {
    @Test
    public void openingDirectlyInPopupWaitsForThePermissionDecision() throws Exception {
        checkPrompt(false);
    }

    @Test
    public void choosingPopupKeepsThePermissionDialogAcrossRecreation() throws Exception {
        checkPrompt(true);
    }

    private void checkPrompt(final boolean choose) throws Exception {
        final var instrument = InstrumentationRegistry.getInstrumentation();
        final Context context = instrument.getTargetContext();
        assertTrue(context.getPackageName().contains(".debug."));
        assumeFalse(Settings.canDrawOverlays(context));
        final var prefs = PreferenceManager.getDefaultSharedPreferences(context);
        final String key = context.getString(R.string.preferred_open_action_key);
        final String last = context.getString(R.string.preferred_open_action_last_selected_key);
        final String previous = prefs.getString(key, null);
        final String previousLast = prefs.getString(last, null);
        try (RejectNetwork network = new RejectNetwork()) {
            prefs.edit().remove(last).putString(key, context.getString(choose
                    ? R.string.always_ask_open_action_key : R.string.popup_player_key)).commit();
            final RouterActivity router = (RouterActivity) instrument.startActivitySync(
                    new Intent(context, RouterActivity.class).setAction(Intent.ACTION_VIEW)
                            .setData(Uri.parse("https://www.youtube.com/watch?v=00000000000"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            try {
                if (choose) {
                    assertTrue(waitFor(() -> visible(context, R.string.popup_player), 20));
                    PlaybackTestUi.clickAccessibilityText(context.getString(R.string.popup_player));
                    PlaybackTestUi.clickAccessibilityText(context.getString(R.string.just_once));
                }
                assertTrue("permission explanation did not appear", waitFor(() ->
                        callOnMain(router::isFinishing)
                                || visible(context, R.string.permission_display_over_apps), 20));
                assertFalse("router finished before a permission decision",
                        callOnMain(router::isFinishing));
                if (choose) {
                    runOnMain(router::recreate);
                    assertTrue("lost popup prompt on recreation", waitFor(() -> callOnMain(() ->
                            activeRouter() != null && activeRouter() != router), 20));
                }
                assertTrue(waitFor(() -> visible(context, R.string.permission_display_over_apps)
                        && visible(context, android.R.string.cancel)
                        && visible(context, R.string.settings), 20));
                final RouterActivity current = callOnMain(PopupPermissionDeviceTest::activeRouter);
                assertTrue(current != null);
                instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                assertTrue(waitFor(() -> callOnMain(current::isFinishing), 20));
                assertFalse(Settings.canDrawOverlays(context));
                assertEquals(0, network.requests.get());
            } finally {
                runOnMain(() -> {
                    final var active = activeRouter();
                    if (active != null) {
                        active.finish();
                    }
                });
            }
        } finally {
            prefs.edit().putString(key, previous).putString(last, previousLast).commit();
        }
    }

    private static RouterActivity activeRouter() {
        for (final var activity : ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)) {
            if (activity instanceof RouterActivity router) {
                return router;
            }
        }
        return null;
    }

    private static boolean visible(final Context context, final int id) {
        final var label = PlaybackTestUi.findNodeByText(context.getString(id));
        if (label == null) {
            return false;
        }
        label.recycle();
        return true;
    }
}
