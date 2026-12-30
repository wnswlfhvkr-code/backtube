package org.schabi.newpipe.fragments.detail;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.text.Layout;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.R;

import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

@RunWith(AndroidJUnit4.class)
@SmallTest
public class VideoDetailPrimaryActionsLayoutTest {
    private static final int[] ACTIONS = {
        R.id.detail_controls_playlist_append, R.id.detail_controls_sleep_timer,
        R.id.detail_controls_popup, R.id.detail_controls_download, R.id.detail_controls_offline_save
    };

    @Test
    public void phoneAndLandscapePaneKeepFiveActionsInOneRowWhenResized() throws Exception {
        onMain(() -> {
            for (final boolean largeLand : new boolean[]{false, true}) {
                final ViewGroup panel = inflatePanel(largeLand, Locale.KOREAN, 1f);
                assertActionsVisible(panel, 320);
                assertActionsVisible(panel, 211);
                assertActionsVisible(panel, 320);
            }
            return null;
        });
    }

    @Test
    public void enlargedLocalizedLabelsAndRtlDoNotClipOrHideActions() throws Exception {
        onMain(() -> {
            final ViewGroup panel = inflatePanel(false, Locale.KOREAN, 2f);
            // A dynamic timer label can be longer than its initial off label.
            final TextView timer = panel.findViewById(R.id.detail_controls_sleep_timer);
            timer.setText(R.string.personal_sleep_timer_end_of_item);
            assertActionsVisible(panel, 211);

            final ViewGroup rtl = inflatePanel(true, Locale.ENGLISH, 1f);
            rtl.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            assertActionsVisible(rtl, 320);
            assertEquals(rtl.getWidth() - rtl.getPaddingRight(),
                    rtl.findViewById(ACTIONS[0]).getRight());
            return null;
        });
    }

    @Test
    public void capabilityHiddenActionDoesNotTakeUpSpace() throws Exception {
        onMain(() -> {
            final ViewGroup panel = inflatePanel(false, Locale.KOREAN, 1f);
            panel.findViewById(R.id.detail_controls_popup).setVisibility(View.GONE);
            assertActionsVisible(panel, 211);
            panel.findViewById(R.id.detail_controls_popup).setVisibility(View.VISIBLE);
            assertActionsVisible(panel, 211);
            return null;
        });
    }

    private static ViewGroup inflatePanel(final boolean largeLand, final Locale locale,
                                         final float fontScale) {
        final Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        final Configuration configuration = new Configuration(target.getResources()
                .getConfiguration());
        configuration.setLocale(locale);
        configuration.orientation = largeLand ? Configuration.ORIENTATION_LANDSCAPE
                : Configuration.ORIENTATION_PORTRAIT;
        configuration.screenLayout = (configuration.screenLayout
                & ~Configuration.SCREENLAYOUT_SIZE_MASK)
                | (largeLand ? Configuration.SCREENLAYOUT_SIZE_LARGE
                : Configuration.SCREENLAYOUT_SIZE_NORMAL);
        configuration.fontScale = fontScale;
        final Context context = new ContextThemeWrapper(
                target.createConfigurationContext(configuration), R.style.LightTheme) {
            @Override
            public ApplicationInfo getApplicationInfo() {
                // Exercise the view's RTL behavior without altering app-wide support flags.
                final ApplicationInfo info = new ApplicationInfo(super.getApplicationInfo());
                info.flags |= ApplicationInfo.FLAG_SUPPORTS_RTL;
                return info;
            }
        };
        final View root = LayoutInflater.from(context)
                .inflate(R.layout.fragment_video_detail, null);
        return root.findViewById(R.id.detail_control_panel);
    }

    private static void assertActionsVisible(final ViewGroup panel, final int widthDp) {
        final int width = dp(panel, widthDp);
        panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        panel.layout(0, 0, width, panel.getMeasuredHeight());
        final boolean rtl = panel.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int edge = rtl ? width - panel.getPaddingRight() : panel.getPaddingLeft();
        int minWidth = Integer.MAX_VALUE;
        int maxWidth = 0;
        for (final int id : ACTIONS) {
            final TextView action = panel.findViewById(id);
            assertNotNull(action);
            if (action.getVisibility() == View.GONE) {
                continue;
            }
            assertEquals(View.VISIBLE, action.getVisibility());
            assertTrue(action.isClickable());
            minWidth = Math.min(minWidth, action.getWidth());
            maxWidth = Math.max(maxWidth, action.getWidth());
            assertTrue(action.getHeight() >= dp(panel, 48));
            assertTrue(action.getLeft() >= panel.getPaddingLeft());
            assertTrue(action.getRight() <= width - panel.getPaddingRight());
            assertTrue(action.getBottom() <= panel.getHeight() - panel.getPaddingBottom());
            assertEquals(panel.getPaddingTop(), action.getTop());
            assertEquals(edge, rtl ? action.getRight() : action.getLeft());
            edge = rtl ? action.getLeft() : action.getRight();

            final Layout label = action.getLayout();
            assertNotNull(label);
            assertTrue(label.getHeight() <= action.getHeight() - action.getCompoundPaddingTop()
                    - action.getCompoundPaddingBottom());
            assertEquals(action.getText().length(), label.getLineEnd(label.getLineCount() - 1));
            for (int line = 0; line < label.getLineCount(); line++) {
                assertEquals(0, label.getEllipsisCount(line));
                assertTrue(label.getLineWidth(line) <= label.getWidth() + 1f);
            }
        }
        assertEquals(rtl ? panel.getPaddingLeft() : width - panel.getPaddingRight(), edge);
        assertTrue(minWidth > 0);
        assertTrue(maxWidth - minWidth <= 1);
    }

    private static int dp(final View view, final int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }

    private static void onMain(final Callable<Void> task) throws Exception {
        final FutureTask<Void> callback = new FutureTask<>(task);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(callback);
        callback.get();
    }
}
