package org.schabi.newpipe.player.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.ActivityPlayerQueueControlBinding;
import org.schabi.newpipe.databinding.PlayerBinding;

import java.util.Locale;
import java.util.concurrent.FutureTask;

@RunWith(AndroidJUnit4.class)
@SmallTest
public class PlayerTimeControlsLayoutTest {
    @Test
    public void longVideoCanStillBeScrubbedInTheSmallestPopup() throws Exception {
        onMain(() -> {
            final PlayerBinding binding = controls(1f, Locale.KOREAN);
            binding.playbackCurrentTime.setText("1:05:33");
            binding.playbackEndTime.setText("2:14:59");
            assertUsable(binding, 150);
        });
    }

    @Test
    public void largeTextLeavesRoomToSeekAndRecoversAfterResizing() throws Exception {
        onMain(() -> {
            final PlayerBinding binding = controls(2f, Locale.ENGLISH);
            binding.playbackCurrentTime.setText("08:35");
            binding.playbackEndTime.setText("20:15");
            final float normalSize = binding.playbackCurrentTime.getTextSize();
            assertUsable(binding, 180);
            binding.playbackCurrentTime.setText("10:11:12");
            binding.playbackEndTime.setText("12:13:14");
            assertUsable(binding, 150);
            assertUsable(binding, 520);
            assertEquals(normalSize, binding.playbackCurrentTime.getTextSize(), 1f);
            assertEquals(normalSize, binding.playbackEndTime.getTextSize(), 1f);
        });
    }

    @Test
    public void timeLabelsResizeWhenTheDurationOrPlayerModeChanges() throws Exception {
        onMain(() -> {
            final PlayerBinding binding = controls(2f, Locale.KOREAN);
            final float size = binding.playbackCurrentTime.getTextSize();
            binding.playbackCurrentTime.setText("00:01");
            binding.playbackEndTime.setText("00:10");
            assertUsable(binding, 280);
            assertEquals(size, binding.playbackCurrentTime.getTextSize(), 1f);
            binding.screenRotationButton.setVisibility(View.VISIBLE);
            binding.playbackEndTime.setText("12:59:59");
            assertUsable(binding, 280);
            assertTrue(binding.playbackCurrentTime.getTextSize() < size);
            binding.playbackEndTime.setVisibility(View.GONE);
            binding.playbackLiveSync.setVisibility(View.VISIBLE);
            layout(binding.bottomControls, 280);
            assertEquals(size, binding.playbackCurrentTime.getTextSize(), 1f);
            binding.playbackLiveSync.setVisibility(View.GONE);
            binding.playbackEndTime.setVisibility(View.VISIBLE);
            binding.playbackEndTime.setText("00:10");
            binding.screenRotationButton.setVisibility(View.GONE);
            assertUsable(binding, 280);
            assertEquals(size, binding.playbackCurrentTime.getTextSize(), 1f);
        });
    }

    @Test
    public void largeTextKeepsTheQueueSeekBarUsableInBothOrientations() throws Exception {
        onMain(() -> {
            for (final int direction : new int[]{Configuration.ORIENTATION_PORTRAIT,
                    Configuration.ORIENTATION_LANDSCAPE}) {
                final Context context = themedContext(2f, Locale.KOREAN, direction);
                final ActivityPlayerQueueControlBinding binding =
                        ActivityPlayerQueueControlBinding.inflate(LayoutInflater.from(context));
                binding.currentTime.setText("10:11:12");
                binding.endTime.setText("12:13:14");
                assertUsable(binding.progressBar, binding.seekBar, binding.currentTime,
                        binding.endTime, 280);
            }
        });
    }

    private static void onMain(final Runnable test) throws Exception {
        final FutureTask<Void> task = new FutureTask<>(test, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get();
    }

    private static Context themedContext(final float fontScale, final Locale locale,
                                         final int orientation) {
        final Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        final Configuration config = new Configuration(target.getResources().getConfiguration());
        config.setLocale(locale);
        config.fontScale = fontScale;
        config.orientation = orientation;
        return new ContextThemeWrapper(target.createConfigurationContext(config),
                R.style.LightTheme);
    }

    private static PlayerBinding controls(final float fontScale, final Locale locale) {
        final Context context = themedContext(fontScale, locale,
                Configuration.ORIENTATION_PORTRAIT);
        final PlayerBinding binding = PlayerBinding.inflate(LayoutInflater.from(context));
        final int padding = context.getResources()
                .getDimensionPixelSize(R.dimen.player_popup_controls_padding);
        binding.bottomControls.setPaddingRelative(padding, 0, padding, 0);
        return binding;
    }

    private static void assertUsable(final PlayerBinding binding, final int widthDp) {
        assertUsable(binding.bottomControls, binding.playbackSeekBar, binding.playbackCurrentTime,
                binding.playbackEndTime, widthDp);
    }

    private static void layout(final View row, final int widthDp) {
        final float density = row.getResources().getDisplayMetrics().density;
        final int width = Math.round(widthDp * density);
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        row.layout(0, 0, width, row.getMeasuredHeight());
    }

    private static void assertUsable(final View row, final View seek, final TextView current,
                                     final TextView end, final int widthDp) {
        layout(row, widthDp);
        final float density = row.getResources().getDisplayMetrics().density;
        final int remaining = seek.getWidth() - seek.getPaddingLeft() - seek.getPaddingRight();
        assertTrue("at " + widthDp + "dp, seek width=" + seek.getWidth()
                + "px, usable track=" + remaining + "px", remaining >= Math.round(24 * density));
        assertEquals(current.getWidth(), end.getWidth());
        for (final TextView label : new TextView[]{current, end}) {
            assertEquals(View.VISIBLE, label.getVisibility());
            assertEquals(1, label.getLineCount());
            assertEquals(0, label.getLayout().getEllipsisCount(0));
            assertTrue(label.getLayout().getLineWidth(0) <= label.getWidth() + 1);
            assertTrue(label.getLayout().getHeight() <= label.getHeight());
        }
    }
}
