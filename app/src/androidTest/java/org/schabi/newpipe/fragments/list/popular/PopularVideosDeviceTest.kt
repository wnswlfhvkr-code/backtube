package org.schabi.newpipe.fragments.list.popular

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.view.iterator
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import com.google.android.material.navigation.NavigationView
import com.google.android.material.tabs.TabLayout
import java.time.Instant
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.R
import org.schabi.newpipe.fragments.MainFragment
import org.schabi.newpipe.settings.tabs.Tab
import org.schabi.newpipe.settings.tabs.TabsJsonHelper

@RunWith(AndroidJUnit4::class)
class PopularVideosDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val requests = AtomicInteger()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val attempt = requests.incrementAndGet()
        val sample = """
            {"rank":1,"title":"Fixture video","channel":"Local test",
             "url":"https://www.youtube.com/watch?v=aaaaaaaaaaa","metric_value":12345,
             "extra":{"id":"aaaaaaaaaaa","duration":"PT2M","channel_id":"UC0123456789012345678901"}}
        """.trimIndent()
        val rows = when (attempt) {
            2 -> emptyList()
            3 -> listOf(sample, "{}")
            else -> listOf(sample)
        }
        val body = """
            {"source":"youtube","country":"KR","updated_at":"${Instant.now()}",
             "count":${rows.size},"items":[${rows.joinToString()}]}
        """.trimIndent()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(if (attempt == 1 || attempt == 5) 503 else 200)
            .message("Fixture").body(body.toResponseBody()).build()
    }.build()

    @Test
    fun drawerSelectsTheHomeTabAndRetryPreservesPlayableResults() = withHome(false) { activity ->
        main {
            val tabs = activity.findViewById<TabLayout>(R.id.main_tab_layout)
            assertEquals(3, tabs.tabCount)
            assertEquals(activity.getString(R.string.popular_videos), tabs.getTabAt(2)?.contentDescription)
            assertEquals(0, requests.get())
            openFromDrawer(activity)
        }
        val screen = main {
            val home = activity.supportFragmentManager.findFragmentById(R.id.fragment_holder) as MainFragment
            assertEquals(2, home.requireView().findViewById<ViewPager>(R.id.pager).currentItem)
            home.childFragmentManager.fragments.filterIsInstance<PopularVideosFragment>().single()
        }
        val view = main { screen.requireView() }
        for (message in listOf(R.string.popular_unavailable, R.string.popular_empty, R.string.popular_partial)) {
            awaitView {
                val status = view.findViewById<TextView>(R.id.popular_message)
                status?.isShown == true && status.text == activity.getString(message) &&
                    (message != R.string.popular_partial || view.findViewById<View>(R.id.itemVideoTitleView)?.isShown == true)
            }
            main {
                if (message == R.string.popular_partial) {
                    assertEquals("Fixture video", view.findViewById<TextView>(R.id.itemVideoTitleView).text.toString())
                }
                assertTrue(view.findViewById<View>(R.id.popular_retry).performClick())
            }
        }
        awaitView {
            view.findViewById<View>(R.id.popular_refresh)?.isShown == true &&
                view.findViewById<TextView>(R.id.itemVideoTitleView)?.text?.toString() == "Fixture video"
        }
        main {
            val source = view.findViewById<TextView>(R.id.popular_provider).text.toString()
            assertTrue(source.contains("xAtlaz Trending Pages"))
            assertTrue(source != activity.getString(R.string.popular_provider))
            assertEquals(4, requests.get())
            assertTrue(view.findViewById<View>(R.id.popular_refresh).performClick())
        }
        awaitView {
            view.findViewById<TextView>(R.id.popular_message)?.text == activity.getString(R.string.popular_retained)
        }
        main {
            assertEquals("Fixture video", view.findViewById<TextView>(R.id.itemVideoTitleView).text.toString())
            assertEquals(5, requests.get())
        }
    }

    @Test
    fun removingTabKeepsDrawerEntryAndRestrictedModeMakesNoRequest() = withHome(true) { activity ->
        main {
            assertEquals(2, activity.findViewById<TabLayout>(R.id.main_tab_layout).tabCount)
            openFromDrawer(activity)
        }
        awaitView {
            activity.findViewById<TextView>(R.id.popular_message)?.text == activity.getString(R.string.popular_restricted)
        }
        main {
            val fm = activity.supportFragmentManager
            assertTrue(fm.findFragmentById(R.id.fragment_holder) is PopularVideosFragment)
            assertFalse(activity.findViewById<View>(R.id.popular_retry).isVisible)
            assertFalse(activity.findViewById<View>(R.id.popular_refresh).isVisible)
            assertEquals(0, requests.get())
            assertTrue(fm.popBackStackImmediate())
            assertTrue(fm.findFragmentById(R.id.fragment_holder) is MainFragment)
        }
    }

    private fun openFromDrawer(activity: MainActivity) {
        val menu = activity.findViewById<NavigationView>(R.id.drawer_layout).menu
        val entries = menu.iterator().asSequence().toList()
        val kiosks = entries.filter { it.groupId == R.id.menu_kiosks_group }
        assertEquals(activity.getString(R.string.duration_live), kiosks.single().title)
        val item = entries.single { it.title == activity.getString(R.string.popular_videos) }
        assertTrue(menu.performIdentifierAction(item.itemId, 0))
        activity.supportFragmentManager.executePendingTransactions()
    }

    private fun withHome(restricted: Boolean, run: (MainActivity) -> Unit) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val tabsKey = context.getString(R.string.saved_tabs_key)
        val modeKey = context.getString(R.string.youtube_restricted_mode_enabled)
        val serviceKey = context.getString(R.string.current_service_key)
        val restore = prefs.edit().putString(tabsKey, prefs.getString(tabsKey, null))
            .putString(serviceKey, prefs.getString(serviceKey, null))
        if (prefs.contains(modeKey)) restore.putBoolean(modeKey, prefs.getBoolean(modeKey, false)) else restore.remove(modeKey)
        val saved = if (restricted) TabsJsonHelper.getJsonToSave(listOf(Tab.HistoryTab(), Tab.BookmarksTab())) else null
        var launched: MainActivity? = null
        try {
            prefs.edit().putString(tabsKey, saved).putBoolean(modeKey, restricted)
                .putString(serviceKey, "YouTube").apply()
            val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = instrumentation.startActivitySync(intent) as MainActivity
            launched = activity
            instrumentation.waitForIdleSync()
            main {
                activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
                    object : FragmentManager.FragmentLifecycleCallbacks() {
                        override fun onFragmentPreCreated(fm: FragmentManager, f: Fragment, state: Bundle?) {
                            if (f !is PopularVideosFragment) return
                            val factory = object : ViewModelProvider.Factory {
                                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                                    return modelClass.cast(PopularVideosViewModel(client))!!
                                }
                            }
                            ViewModelProvider(f, factory)[PopularVideosViewModel::class.java]
                        }
                    },
                    true
                )
            }
            run(activity)
        } finally {
            main { launched?.finish() }
            instrumentation.waitForIdleSync()
            restore.apply()
        }
    }

    private fun awaitView(ready: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 20000
        do {
            instrumentation.waitForIdleSync()
            if (main(ready)) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < until)
        throw AssertionError("Timed out waiting for chart UI after $requests requests")
    }

    private fun <T> main(action: () -> T): T {
        val task = FutureTask(action)
        instrumentation.runOnMainSync(task)
        return task.get()
    }
}
