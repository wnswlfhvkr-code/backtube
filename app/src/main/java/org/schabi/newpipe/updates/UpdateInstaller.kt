package org.schabi.newpipe.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.app.PendingIntentCompat
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import org.schabi.newpipe.R

internal class RejectedApk(@StringRes val messageRes: Int) : IOException()

internal object UpdateInstaller {
    @Suppress("DEPRECATION")
    private fun PackageInfo.currentSigners() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        signingInfo?.apkContentsSigners
    } else {
        signatures
    }.orEmpty().toSet()

    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, expectedCode: Long? = null): Long {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val manager = context.packageManager
        val apk = manager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw RejectedApk(R.string.update_bad_file)
        if (apk.packageName != context.packageName) throw RejectedApk(R.string.update_wrong_app)
        val installed = manager.getPackageInfo(context.packageName, flags)
        val signers = apk.currentSigners()
        if (signers.isEmpty() || signers != installed.currentSigners()) {
            throw RejectedApk(R.string.update_wrong_signer)
        }
        val code = PackageInfoCompat.getLongVersionCode(apk)
        if (code <= PackageInfoCompat.getLongVersionCode(installed)) {
            throw RejectedApk(R.string.update_old_apk)
        }
        if (expectedCode != null && code != expectedCode) throw InvalidUpdate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            (apk.applicationInfo?.minSdkVersion ?: 0) > Build.VERSION.SDK_INT
        ) {
            throw RejectedApk(R.string.update_incompatible)
        }
        return code
    }

    // Called only after an explicit Install tap. No public file or URI grant is needed.
    fun install(context: Context, file: File, code: Long) {
        verify(context, file, code)
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(file.length())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0L, file.length()).use { output ->
                    file.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                if (Thread.interrupted()) throw InterruptedIOException()
                // PackageInstaller supplies the result extras, so the explicit callback must be mutable.
                val callback = PendingIntentCompat.getBroadcast(
                    context,
                    id,
                    Intent(context, UpdateInstallReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT,
                    true
                )
                session.commit(checkNotNull(callback).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> return

            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm != null) {
                    try {
                        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        return
                    } catch (_: RuntimeException) {
                        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                        runCatching { context.packageManager.packageInstaller.abandonSession(id) }
                    }
                }
            }
        }
        val message = when (status) {
            PackageInstaller.STATUS_FAILURE_STORAGE -> R.string.update_storage_error
            PackageInstaller.STATUS_FAILURE_BLOCKED -> R.string.update_allow_install
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> R.string.update_incompatible
            else -> R.string.update_install_failed
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}
