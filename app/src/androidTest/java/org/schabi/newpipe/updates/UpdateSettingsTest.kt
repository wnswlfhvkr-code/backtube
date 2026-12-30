package org.schabi.newpipe.updates

import android.content.Intent
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.schabi.newpipe.BuildConfig
import org.schabi.newpipe.R
import org.schabi.newpipe.settings.MainSettingsFragment
import org.schabi.newpipe.settings.SettingsActivity
import org.schabi.newpipe.settings.SettingsResourceRegistry
import org.schabi.newpipe.settings.UpdateSettingsFragment

@RunWith(AndroidJUnit4::class)
class UpdateSettingsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun notificationOpensUpdatesAndBackReturnsToSettings() {
        withSettings(fromNotification = true) { activity ->
            val manager = activity.supportFragmentManager
            val page = manager.findFragmentById(R.id.settings_fragment_holder) as UpdateSettingsFragment
            assertTrue(page.requireArguments().getBoolean(UpdateSettingsFragment.CHECK_NOW))
            assertTrue(page.requirePreference<Preference>(R.string.local_update_key).isEnabled)
            assertTrue(manager.popBackStackImmediate())
            assertTrue(manager.findFragmentById(R.id.settings_fragment_holder) is MainSettingsFragment)
        }
    }

    @Test
    fun presentsDownloadProgressAndErrorsWithoutNetworkOrInstalling() {
        withSettings(fromNotification = true) { activity ->
            val manager = activity.supportFragmentManager
            val page = manager.findFragmentById(R.id.settings_fragment_holder) as UpdateSettingsFragment
            // The debug package has no online channel. Feed its observer the UI states directly.
            val model = ViewModelProvider(page)[UpdateViewModel::class.java]
            val display = model.state as MutableLiveData<UpdateState>
            val action = page.requirePreference<Preference>(R.string.update_action_key)
            val local = page.requirePreference<Preference>(R.string.local_update_key)
            val check = page.requirePreference<Preference>(R.string.manual_update_key)
            val build = BuildConfig.VERSION_CODE + 1
            display.value = UpdateState.Available(Release(build, "v0.29.1-backtube.$build", UpdateChannel.TEST, 65536, ""))
            val releases = page.requirePreference<Preference>(R.string.github_releases_key)
            assertEquals("v0.29.1-backtube.$build", releases.summary)
            assertTrue(action.isVisible && action.isEnabled)
            assertEquals(context.getString(R.string.update_download, build), action.title)
            display.value = UpdateState.Busy(R.string.update_downloading, 53)
            assertEquals(context.getString(R.string.update_downloading, 53), action.title)
            assertFalse(local.isEnabled)
            display.value = UpdateState.Busy(R.string.update_verifying)
            assertEquals(context.getString(R.string.update_verifying), action.title)
            display.value = UpdateState.Idle(R.string.update_wrong_signer, fromFile = true)
            assertTrue(local.isEnabled)
            assertFalse(action.isVisible)
            assertEquals(context.getString(R.string.update_wrong_signer), local.summary)
            display.value = UpdateState.Current(BuildConfig.VERSION_CODE)
            assertFalse(action.isVisible)
            assertEquals(context.getString(R.string.update_no_newer, BuildConfig.VERSION_CODE), check.summary)
            assertEquals(context.getString(R.string.update_local_hint), local.summary)
        }
    }

    @Test
    fun updatesRemainVisibleAndSearchableWithoutUpstreamSigningKey() {
        val key = context.getString(R.string.update_app_key)
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val enabledBefore = preferences.getBoolean(key, false)
        withSettings(fromNotification = false) { activity ->
            val manager = activity.supportFragmentManager
            val main = manager.findFragmentById(R.id.settings_fragment_holder) as MainSettingsFragment
            val entry = main.requirePreference<Preference>(R.string.update_pref_screen_key)
            assertTrue(entry.isVisible)
            assertTrue(SettingsResourceRegistry.getInstance().getEntryByPreferencesResId(R.xml.update_settings).isSearchable)
            activity.onPreferenceStartFragment(main, entry)
            manager.executePendingTransactions()
            val page = manager.findFragmentById(R.id.settings_fragment_holder) as UpdateSettingsFragment
            val local = page.requirePreference<Preference>(R.string.local_update_key)
            assertTrue(local.isVisible && local.isEnabled)
            val version = page.requirePreference<Preference>(R.string.installed_update_key)
            assertTrue(version.summary.toString().contains(BuildConfig.VERSION_CODE.toString()))
            assertFalse(page.requirePreference<Preference>(R.string.update_action_key).isVisible)
            assertEquals(enabledBefore, preferences.getBoolean(key, false))
        }
    }

    private fun withSettings(fromNotification: Boolean, block: (SettingsActivity) -> Unit) {
        val intent = Intent(context, SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(UpdateSettingsFragment.CHECK_NOW, fromNotification)
        val activity = instrumentation.startActivitySync(intent) as SettingsActivity
        try {
            val task = FutureTask {
                activity.supportFragmentManager.executePendingTransactions()
                block(activity)
            }
            instrumentation.runOnMainSync(task)
            task.get(15, TimeUnit.SECONDS)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }
}
