package org.schabi.newpipe.updates

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.schabi.newpipe.BuildConfig
import org.schabi.newpipe.R

// File.createTempFile may use a negative random number on Android 6.
internal fun isUpdateCacheName(name: String): Boolean = name.matches(Regex("""backtube--?[0-9]+\.apk"""))

internal sealed interface UpdateState {
    data class Idle(
        @StringRes val message: Int? = null,
        val fromFile: Boolean = false
    ) : UpdateState
    data class Current(val published: Int) : UpdateState
    data class Busy(@StringRes val message: Int, val percent: Int = 0) : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Ready(val file: File, val code: Long) : UpdateState
}

internal class UpdateViewModel(
    private val app: Application,
    private val saved: SavedStateHandle
) : AndroidViewModel(app) {
    val channel = UpdateChannel.forPackage(app.packageName)
    private val directory = File(app.cacheDir, "updates")
    private val mutableState = MutableLiveData<UpdateState>(UpdateState.Idle())
    val state: LiveData<UpdateState> = mutableState
    private var operation: Job? = null
    private var active: UpdateClient? = null

    init {
        // Some devices restart the process while the user grants the install permission.
        val cached = saved.get<String>(CACHED_APK)
        if (cached != null && isUpdateCacheName(cached)) {
            val file = File(directory, cached)
            start(R.string.update_verifying, R.string.update_read_failed) {
                UpdateState.Ready(file, UpdateInstaller.verify(app, file))
            }
        }
    }

    fun check() {
        val build = channel ?: return
        start(R.string.checking_updates_toast, R.string.update_check_failed) { client ->
            val release = client.check(build)
            when {
                release == null -> UpdateState.Idle(R.string.update_unpublished)
                release.code <= BuildConfig.VERSION_CODE -> UpdateState.Current(release.code)
                else -> UpdateState.Available(release)
            }
        }
    }

    fun download(release: Release) {
        start(R.string.update_downloading, R.string.update_download_failed) { client ->
            prepare(release.code.toLong()) { file ->
                file.outputStream().use { output ->
                    client.download(release, output) { percent ->
                        progress(client, UpdateState.Busy(R.string.update_downloading, percent))
                    }
                }
                progress(client, UpdateState.Busy(R.string.update_verifying))
            }
        }
    }

    fun importApk(uri: Uri) {
        start(R.string.update_verifying, R.string.update_read_failed) {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw RejectedApk(R.string.update_bad_file)
            prepare(null) { file ->
                val input = app.contentResolver.openInputStream(uri) ?: throw IOException()
                input.use {
                    file.outputStream().use { output -> copyApk(input, output, null) {} }
                }
            }
        }
    }

    private fun prepare(expected: Long?, write: (File) -> Unit): UpdateState.Ready {
        directory.mkdirs()
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val file = File.createTempFile("backtube-", ".apk", directory)
        try {
            write(file)
            return UpdateState.Ready(file, UpdateInstaller.verify(app, file, expected))
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    fun install() {
        val ready = state.value as? UpdateState.Ready ?: return
        start(R.string.update_preparing, R.string.update_install_failed, ready.file) {
            UpdateInstaller.install(app, ready.file, ready.code)
            ready
        }
    }

    private fun progress(client: UpdateClient, next: UpdateState.Busy) {
        viewModelScope.launch {
            if (active === client) mutableState.value = next
        }
    }

    private fun start(
        @StringRes label: Int,
        @StringRes failure: Int,
        keep: File? = null,
        work: (UpdateClient) -> UpdateState
    ) {
        if (active != null) return
        if (keep == null) discard()
        val client = UpdateClient()
        active = client
        mutableState.value = UpdateState.Busy(label)
        operation = viewModelScope.launch {
            var result: UpdateState? = null
            try {
                runInterruptible(Dispatchers.IO) { result = work(client) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val message = when (e) {
                    is RejectedApk -> e.messageRes

                    is GitHubRateLimit -> R.string.update_rate_limited

                    is InvalidUpdate -> if (failure == R.string.update_read_failed) {
                        R.string.update_bad_file
                    } else {
                        R.string.update_integrity_error
                    }

                    else -> failure
                }
                result = UpdateState.Idle(message, fromFile = failure == R.string.update_read_failed)
            } finally {
                val file = (result as? UpdateState.Ready)?.file
                if (active === client) {
                    active = null
                    if (file == null) keep?.delete()
                    saved[CACHED_APK] = file?.name
                    mutableState.value = result ?: UpdateState.Idle(R.string.update_cancelled)
                } else {
                    file?.delete()
                }
            }
        }
    }

    fun cancel() {
        val client = active ?: return
        active = null
        operation?.cancel()
        client.cancel()
        mutableState.value = UpdateState.Idle(R.string.update_cancelled)
    }

    private fun discard() {
        saved.remove<String>(CACHED_APK)
        (state.value as? UpdateState.Ready)?.file?.delete()
    }

    override fun onCleared() {
        cancel()
        discard()
    }

    private companion object {
        const val CACHED_APK = "verified_apk"
    }
}
