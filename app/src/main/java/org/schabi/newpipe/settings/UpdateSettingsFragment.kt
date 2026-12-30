package org.schabi.newpipe.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import androidx.fragment.app.viewModels
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import org.schabi.newpipe.BuildConfig
import org.schabi.newpipe.NewVersionWorker
import org.schabi.newpipe.R
import org.schabi.newpipe.local.feed.notifications.NotificationHelper
import org.schabi.newpipe.updates.BacktubeReleases
import org.schabi.newpipe.updates.UpdateChannel
import org.schabi.newpipe.updates.UpdateState
import org.schabi.newpipe.updates.UpdateViewModel
import org.schabi.newpipe.util.external_communication.ShareUtils

class UpdateSettingsFragment : BasePreferenceFragment() {
    private val model: UpdateViewModel by viewModels()
    private lateinit var action: Preference
    private lateinit var check: Preference
    private lateinit var releases: Preference
    private lateinit var local: Preference
    private lateinit var automatic: SwitchPreferenceCompat
    private lateinit var notificationSettings: Preference
    private val selectApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importApk)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResourceRegistry()
        val edition = when (model.channel) {
            UpdateChannel.PERSONAL -> R.string.update_personal
            UpdateChannel.TEST -> R.string.update_test
            null -> R.string.update_local_build
        }
        requirePreference<Preference>(R.string.installed_update_key).summary = getString(
            R.string.update_build,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
            getString(edition)
        )

        action = requirePreference(R.string.update_action_key)
        check = requirePreference(R.string.manual_update_key)
        releases = requirePreference<Preference>(R.string.github_releases_key).apply {
            isVisible = model.channel != null
            setOnPreferenceClickListener {
                val release = (model.state.value as? UpdateState.Available)?.release
                ShareUtils.openUrlInBrowser(requireContext(), release?.page ?: BacktubeReleases.PAGE)
                true
            }
        }
        local = requirePreference(R.string.local_update_key)
        automatic = requirePreference(R.string.update_app_key)
        automatic.isVisible = model.channel != null
        check.isVisible = model.channel != null
        notificationSettings = Preference(preferenceManager.context).apply {
            setTitle(R.string.update_notification_settings)
            isIconSpaceReserved = false
            isVisible = false
            isPersistent = false
            setOnPreferenceClickListener {
                openNotificationSettings()
                true
            }
        }
        preferenceScreen.addPreference(notificationSettings)

        check.setOnPreferenceClickListener {
            model.check()
            true
        }
        local.setOnPreferenceClickListener {
            try {
                selectApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(requireContext(), R.string.update_picker_error, Toast.LENGTH_LONG).show()
            }
            true
        }
        automatic.setOnPreferenceChangeListener { _, value ->
            automatic.isChecked = value as Boolean
            if (!value) NewVersionWorker.cancel(requireContext())
            updateNotificationHint()
            true
        }
        action.setOnPreferenceClickListener {
            when (val state = model.state.value) {
                is UpdateState.Busy -> model.cancel()
                is UpdateState.Available -> model.download(state.release)
                is UpdateState.Ready -> installOrRequestPermission()
                else -> Unit
            }
            true
        }
    }

    override fun onViewCreated(rootView: View, savedInstanceState: Bundle?) {
        super.onViewCreated(rootView, savedInstanceState)
        model.state.observe(viewLifecycleOwner, ::render)
        if (savedInstanceState == null && arguments?.getBoolean(CHECK_NOW) == true) {
            model.check()
        }
    }

    override fun onResume() {
        super.onResume()
        updateNotificationHint()
        model.state.value?.let(::render)
    }

    private fun updateNotificationHint() {
        if (!automatic.isVisible) return
        val blocked = automatic.isChecked && !NewVersionWorker.canNotify(requireContext())
        notificationSettings.isVisible = blocked
        automatic.setSummary(if (blocked) R.string.update_notifications_off else R.string.update_auto_hint)
        if (automatic.isChecked && !blocked) NewVersionWorker.enqueueIfEnabled(requireContext())
    }

    private fun openNotificationSettings() {
        val context = requireContext()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                NotificationManagerCompat.from(context).areNotificationsEnabled()
            ) {
                startActivity(
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, getString(R.string.app_update_notification_channel_id))
                )
            } else {
                NotificationHelper.openNewPipeSystemNotificationSettings(context)
            }
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.update_notifications_off, Toast.LENGTH_LONG).show()
        }
    }

    private fun render(state: UpdateState) {
        val busy = state is UpdateState.Busy
        check.isEnabled = !busy
        local.isEnabled = !busy
        action.isVisible = state is UpdateState.Busy || state is UpdateState.Available || state is UpdateState.Ready
        action.isEnabled = true
        check.setSummary(R.string.update_check_hint)
        releases.summary = BacktubeReleases.REPO
        local.setSummary(R.string.update_local_hint)
        when (state) {
            is UpdateState.Idle -> {
                if (state.message != null) {
                    val preference = if (state.fromFile || !check.isVisible) local else check
                    preference.setSummary(state.message)
                }
            }

            is UpdateState.Current -> check.summary = getString(R.string.update_no_newer, state.published)

            is UpdateState.Busy -> {
                action.title = if (state.message == R.string.update_downloading) {
                    getString(R.string.update_downloading, state.percent)
                } else {
                    getString(state.message)
                }
                action.isEnabled = state.message != R.string.update_preparing
                action.summary = if (action.isEnabled) getString(R.string.update_tap_cancel) else null
            }

            is UpdateState.Available -> {
                action.title = getString(R.string.update_download, state.release.code)
                releases.summary = state.release.tag
                val size = Formatter.formatFileSize(requireContext(), state.release.size)
                action.summary = getString(R.string.update_size, size)
            }

            is UpdateState.Ready -> {
                action.title = getString(R.string.update_install, state.code)
                action.setSummary(if (canInstall()) R.string.update_ready else R.string.update_allow_install)
            }
        }
    }

    private fun canInstall(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || requireContext().packageManager.canRequestPackageInstalls()

    private fun installOrRequestPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !canInstall()) {
            val uri = "package:${requireContext().packageName}".toUri()
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, uri))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(requireContext(), R.string.update_settings_error, Toast.LENGTH_LONG).show()
            }
        } else {
            model.install()
        }
    }

    companion object {
        const val CHECK_NOW = "backtube.checkUpdate"

        @JvmStatic
        fun fromNotification() = UpdateSettingsFragment().apply {
            arguments = Bundle().apply { putBoolean(CHECK_NOW, true) }
        }
    }
}
