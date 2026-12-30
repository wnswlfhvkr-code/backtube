package org.schabi.newpipe.updates

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal const val MAX_APK_BYTES = 100L * 1024 * 1024

internal class GitHubRateLimit : IOException()

// A single user operation. Do not attach extractor cookies or credentials to GitHub requests.
internal class UpdateClient(private val calls: Call.Factory = client) {
    @Volatile
    private var currentCall: Call? = null

    fun cancel() = currentCall?.cancel()

    private fun get(request: Request): Response {
        val call = calls.newCall(request)
        currentCall = call
        if (Thread.interrupted()) throw InterruptedIOException()
        return call.execute()
    }

    fun check(channel: UpdateChannel): Release? {
        var latest: Release? = null
        for (page in 1..MAX_PAGES) {
            // GitHub may interleave the two channels with unrelated releases. Use Link only
            // as a continuation signal, never as the next request URL.
            val url = BacktubeReleases.FEED + if (page == 1) "" else "&page=$page"
            val request = Request.Builder().url(url)
                .header("Accept", "application/vnd.github+json").build()
            get(request).use { response ->
                if (response.code == 429 || response.code == 403 &&
                    (response.header("X-RateLimit-Remaining") == "0" || response.header("Retry-After") != null)
                ) {
                    throw GitHubRateLimit()
                }
                if (response.code != 200) throw IOException("Update check returned HTTP ${response.code}")
                val source = response.body.source()
                if (source.request(MAX_FEED_BYTES + 1)) throw InvalidUpdate()
                val candidate = BacktubeReleases.latest(source.readUtf8(), channel)
                if (candidate != null && candidate.code > (latest?.code ?: 0)) latest = candidate
                if (response.headers("Link").none { it.contains("rel=\"next\"") }) return latest
            }
        }
        return latest
    }

    fun download(release: Release, output: OutputStream, progress: (Int) -> Unit) {
        var request = Request.Builder().url(release.url).build()
        repeat(4) {
            get(request).use { response ->
                if (response.isRedirect) {
                    val url = BacktubeReleases.redirect(response.header("Location").orEmpty())
                    request = Request.Builder().url(url).build()
                } else {
                    if (response.code != 200) throw IOException("Download returned HTTP ${response.code}")
                    copyApk(response.body.byteStream(), output, release, onProgress = progress)
                    return
                }
            }
        }
        throw InvalidUpdate()
    }

    private companion object {
        const val MAX_PAGES = 5
        const val MAX_FEED_BYTES = 4L * 1024 * 1024
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .callTimeout(4, TimeUnit.MINUTES)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}

internal fun copyApk(
    input: InputStream,
    output: OutputStream,
    release: Release?,
    limit: Long = MAX_APK_BYTES,
    onProgress: (Int) -> Unit
) {
    val digest = release?.let { MessageDigest.getInstance("SHA-256") }
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    var percent = -1
    while (true) {
        if (Thread.interrupted()) throw InterruptedIOException()
        val read = input.read(buffer)
        if (read == -1) break
        total += read
        if (read == 0 || total > limit || release != null && total > release.size) throw InvalidUpdate()
        output.write(buffer, 0, read)
        digest?.update(buffer, 0, read)
        if (release != null) {
            val newPercent = (total * 100 / release.size).toInt()
            if (percent != newPercent) {
                percent = newPercent
                onProgress(percent)
            }
        }
    }
    if (total == 0L || release != null &&
        (total != release.size || digest?.digest()?.toHexString() != release.sha256)
    ) {
        throw InvalidUpdate()
    }
}
