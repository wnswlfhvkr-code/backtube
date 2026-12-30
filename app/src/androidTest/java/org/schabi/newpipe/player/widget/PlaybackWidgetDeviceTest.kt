package org.schabi.newpipe.player.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.FutureTask
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.R
import org.schabi.newpipe.player.PlayerType

@RunWith(AndroidJUnit4::class)
class PlaybackWidgetDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val component = ComponentName(context, PlaybackWidgetProvider::class.java)

    @Test
    fun privateReceiverHasNoPeriodicWakeup() {
        @Suppress("DEPRECATION")
        val receiver = context.packageManager.getReceiverInfo(component, 0)
        assertFalse(receiver.exported)
        val info = AppWidgetManager.getInstance(context).installedProviders.single { it.provider == component }
        assertEquals(0, info.updatePeriodMillis)
        assertEquals(AppWidgetProviderInfo.RESIZE_VERTICAL, info.resizeMode)
        assertEquals(R.layout.widget_idle, info.initialLayout)
    }

    @Test
    fun coldLauncherEventsAndOldButtonsCannotCreateAPlayer() = onMain {
        val provider = PlaybackWidgetProvider()
        val manager = AppWidgetManager.getInstance(context)
        assertNull(WidgetPlayerUi.current)
        provider.onUpdate(context, manager, intArrayOf(42))
        provider.onAppWidgetOptionsChanged(context, manager, 42, Bundle())
        provider.onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        WidgetCommand.entries.forEach {
            provider.onReceive(context, Intent(it.name).putExtra(PlaybackWidgetProvider.SESSION_ID, 123L))
        }
        assertNull(WidgetPlayerUi.current)
        for (expanded in listOf(false, true)) {
            val idle = WidgetViews.idle(context, expanded).apply(context, FrameLayout(context))
            assertTrue(idle.isClickable)
            assertNull(idle.findViewById<View>(R.id.widget_toggle))
            assertNull(idle.findViewById<View>(R.id.widget_stop))
        }
    }

    @Test
    fun compactViewClearsOldArtAndDisablesNextAtTheEnd() = onMain {
        checkPlayback(false)
    }

    @Test
    fun expandedViewAlsoUpdatesModePositionAndStop() = onMain {
        checkPlayback(true)
    }

    private fun checkPlayback(expanded: Boolean) {
        val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        val first = WidgetPlayback("A", "Artist", bitmap, 1, 3, PlayerType.AUDIO, WidgetTransport.PAUSE, true)
        val view = WidgetViews.playback(context, first, 123L, bitmap, expanded).apply(context, FrameLayout(context))
        val art = view.findViewById<ImageView>(R.id.widget_artwork)
        val toggle = view.findViewById<ImageButton>(R.id.widget_toggle)
        val next = view.findViewById<ImageButton>(R.id.widget_next)
        assertTrue(art.drawable is BitmapDrawable)
        assertTrue(view.findViewById<View>(R.id.widget_track).isClickable)
        assertTrue(view.findViewById<View>(R.id.widget_previous).isClickable)
        assertEquals(context.getString(R.string.pause), toggle.contentDescription)
        assertTrue(next.isEnabled)
        assertEquals(255, next.imageAlpha)

        val last = WidgetPlayback("C", "", null, 3, 3, PlayerType.POPUP, WidgetTransport.PLAY, false)
        WidgetViews.playback(context, last, 123L, null, expanded).reapply(context, view)
        assertEquals("C", view.findViewById<TextView>(R.id.widget_title).text.toString())
        assertFalse(art.drawable is BitmapDrawable)
        assertEquals(context.getString(R.string.play), toggle.contentDescription)
        assertFalse(next.isEnabled)
        assertTrue(next.imageAlpha < 255)
        if (expanded) {
            assertTrue(view.findViewById<View>(R.id.widget_stop).isClickable)
            assertEquals(context.getString(R.string.widget_position, 3, 3), view.findViewById<TextView>(R.id.widget_position).text.toString())
            assertEquals(context.getString(R.string.controls_popup_title), view.findViewById<TextView>(R.id.widget_mode).text.toString())
        } else {
            assertNull(view.findViewById<View>(R.id.widget_stop))
        }
        WidgetViews.playback(context, first, 123L, bitmap, expanded).reapply(context, view)
        assertTrue(next.isEnabled)
        assertEquals(255, next.imageAlpha)
        checkButtonBounds(view as ViewGroup, expanded)
    }

    private fun checkButtonBounds(root: ViewGroup, expanded: Boolean) {
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
        fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(dp(size), View.MeasureSpec.EXACTLY)
        // Test the tightest supported size, not just the launcher's roomy default grid.
        root.measure(exact(250), exact(if (expanded) 132 else 48))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val panel = Rect(0, 0, root.width, root.height)
        val bounds = mutableListOf<Rect>()
        val controls = mutableListOf(R.id.widget_previous, R.id.widget_toggle, R.id.widget_next)
        if (expanded) controls.add(R.id.widget_stop)
        for (id in controls) {
            val button = root.findViewById<ImageButton>(id)
            val rect = Rect(0, 0, button.width, button.height)
            root.offsetDescendantRectToMyCoords(button, rect)
            assertTrue(panel.contains(rect))
            assertEquals(dp(48), rect.width())
            assertEquals(dp(48), rect.height())
            assertFalse(bounds.any { Rect.intersects(it, rect) })
            bounds.add(rect)
        }
        assertTrue(root.findViewById<TextView>(R.id.widget_title).width > 0)
    }

    private fun onMain(block: () -> Unit) {
        val task = FutureTask { block() }
        instrumentation.runOnMainSync(task)
        task.get()
    }
}
