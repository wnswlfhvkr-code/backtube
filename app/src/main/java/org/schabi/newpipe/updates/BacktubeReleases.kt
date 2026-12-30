package org.schabi.newpipe.updates

import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonParserException
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class UpdateChannel(private val packageId: String) {
    PERSONAL("org.schabi.newpipe.personal"),
    TEST("org.schabi.newpipe.continuous.work");

    fun fileName(code: Int) = when (this) {
        PERSONAL -> "backtube-v$code-personal-release.apk"
        TEST -> "backtube-$code-update-test.apk"
    }

    companion object {
        fun forPackage(packageName: String) = entries.firstOrNull { it.packageId == packageName }
    }
}

internal data class Release(val code: Int, val tag: String, val channel: UpdateChannel, val size: Long, val sha256: String) {
    val url get() = "${BacktubeReleases.PAGE}/download/$tag/${channel.fileName(code)}"
    val page get() = "${BacktubeReleases.PAGE}/tag/$tag"
}

internal class InvalidUpdate : IOException()

internal object BacktubeReleases {
    const val REPO = "wnswlfhvkr-code/backtube"
    const val PAGE = "https://github.com/$REPO/releases"
    const val FEED = "https://api.github.com/repos/$REPO/releases?per_page=30"
    private val tagPattern = Regex("""v\d+\.\d+\.\d+-backtube\.([1-9]\d*)""")
    private val digestPattern = Regex("sha256:([0-9a-f]{64})")
    private val assetHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")

    // The most recent entry may be an older build or have only source archives.
    fun latest(json: String, channel: UpdateChannel): Release? {
        val releases = try {
            JsonParser.array().from(json)
        } catch (e: JsonParserException) {
            throw IOException(e)
        }
        var latest: Release? = null
        for (release in releases.filterIsInstance<JsonObject>()) {
            if (release["draft"] != false || release["prerelease"] != false) continue
            val tag = release.getString("tag_name") ?: continue
            val code = tagPattern.matchEntire(tag)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (code <= (latest?.code ?: 0)) continue
            val name = channel.fileName(code)
            val asset = release.getArray("assets").orEmpty().filterIsInstance<JsonObject>()
                .firstOrNull { it["name"] == name && it["state"] == "uploaded" } ?: continue
            val size = asset.getLong("size")
            val digest = digestPattern.matchEntire(asset.getString("digest").orEmpty())
            if (size !in 1..MAX_APK_BYTES || digest == null) throw InvalidUpdate()
            val candidate = Release(code, tag, channel, size, digest.groupValues[1])
            if (asset["browser_download_url"] != candidate.url) throw InvalidUpdate()
            latest = candidate
        }
        return latest
    }

    fun redirect(location: String): HttpUrl {
        val url = location.toHttpUrlOrNull() ?: throw InvalidUpdate()
        if (!url.isHttps || url.host !in assetHosts || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty()
        ) {
            throw InvalidUpdate()
        }
        return url
    }
}
