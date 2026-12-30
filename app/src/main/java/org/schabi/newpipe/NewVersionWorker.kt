package org.schabi.newpipe

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.IOException
import org.schabi.newpipe.settings.SettingsActivity
import org.schabi.newpipe.settings.UpdateSettingsFragment
import org.schabi.newpipe.updates.UpdateChannel
import org.schabi.newpipe.updates.UpdateClient
import org.schabi.newpipe.util.ReleaseVersionUtil

class NewVersionWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    private val client = UpdateClient()

    override fun doWork(): Result {
        val app = applicationContext
        val channel = UpdateChannel.forPackage(app.packageName) ?: return Result.success()
        if (!shouldCheck(app)) return Result.success()

        val prefs = PreferenceManager.getDefaultSharedPreferences(app)
        // Throttle failed requests too. An explicit check in Settings always bypasses this.
        prefs.edit {
            putLong(app.getString(R.string.update_expiry_key), ReleaseVersionUtil.coerceUpdateCheckExpiry(null))
        }
        val release = try {
            client.check(channel)
        } catch (_: IOException) {
            return Result.failure()
        } ?: return Result.success()
        if (isStopped || release.code <= BuildConfig.VERSION_CODE || !enabled(app)) return Result.success()

        val target = Intent(app, SettingsActivity::class.java)
            .putExtra(UpdateSettingsFragment.CHECK_NOW, true)
        val notification = NotificationCompat.Builder(app, app.getString(R.string.app_update_notification_channel_id))
            .setSmallIcon(R.drawable.ic_newpipe_update)
            .setAutoCancel(true)
            .setContentIntent(PendingIntentCompat.getActivity(app, NOTIFICATION_ID, target, 0, false))
            .setContentTitle(app.getString(R.string.update_notify_title))
            .setContentText(app.getString(R.string.update_notify_body, release.code))
            .build()
        val manager = NotificationManagerCompat.from(app)
        if (manager.areNotificationsEnabled()) {
            manager.notify(NOTIFICATION_ID, notification)
        }
        return Result.success()
    }

    override fun onStopped() {
        client.cancel()
        super.onStopped()
    }

    companion object {
        private const val WORK = "backtube-update-check"
        private const val NOTIFICATION_ID = 2000

        fun canNotify(context: Context): Boolean {
            val manager = NotificationManagerCompat.from(context)
            if (!manager.areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
            val id = context.getString(R.string.app_update_notification_channel_id)
            return manager.getNotificationChannel(id)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
        }

        private fun enabled(context: Context): Boolean = PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.update_app_key), false)

        private fun shouldCheck(context: Context): Boolean {
            if (!enabled(context) || !canNotify(context)) return false
            val expiry = PreferenceManager.getDefaultSharedPreferences(context)
                .getLong(context.getString(R.string.update_expiry_key), 0)
            return ReleaseVersionUtil.isLastUpdateCheckExpired(expiry)
        }

        @JvmStatic
        fun enqueueIfEnabled(context: Context) {
            if (UpdateChannel.forPackage(context.packageName) == null || !shouldCheck(context)) return
            val request = OneTimeWorkRequestBuilder<NewVersionWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }
}
