package org.schabi.newpipe.updates

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BacktubeReleasesTest {
    private val apk = "test payload".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).toHexString()
    private val personal = UpdateChannel.PERSONAL

    @Test
    fun `selects highest numeric release independent of order and empty releases`() {
        val feed = """[{"tag_name":"v0.29.1-backtube.1100","assets":[]},
            ${entry(999)},${entry(1044)},${entry(1041)},${entry(1050, prerelease = true)},
            ${entry(1051, draft = true)}]"""
        val result = BacktubeReleases.latest(feed, personal)!!
        assertEquals(1044, result.code)
        assertEquals(sha, result.sha256)
        assertEquals(apk.size.toLong(), result.size)
        assertEquals(
            "https://github.com/wnswlfhvkr-code/backtube/releases/download/" +
                "v0.29.1-backtube.1044/backtube-v1044-personal-release.apk",
            result.url
        )
    }

    @Test
    fun `keeps personal and test packages separate`() {
        assertEquals(personal, UpdateChannel.forPackage("org.schabi.newpipe.personal"))
        assertEquals(UpdateChannel.TEST, UpdateChannel.forPackage("org.schabi.newpipe.continuous.work"))
        assertNull(UpdateChannel.forPackage("org.schabi.newpipe.debug.work"))
        assertNull(UpdateChannel.forPackage("org.schabi.newpipe.personal.other"))
        val feed = "[${entry(1051)},${entry(1049, "backtube-1049-update-test.apk")}]"
        assertEquals(1049, BacktubeReleases.latest(feed, UpdateChannel.TEST)?.code)
        assertEquals(1051, BacktubeReleases.latest(feed, personal)?.code)
        assertNull(BacktubeReleases.latest("[${entry(1051)}]", UpdateChannel.TEST))
        assertNull(BacktubeReleases.latest("[]", personal))
    }

    @Test
    fun `skips wrong tag name file name and incomplete upload`() {
        val feed = """[${entry(1051, "backtube-v1050-personal-release.apk")},
            ${entry(1051).replace("uploaded", "starter")},
            ${entry(1051).replace("v0.29.1-backtube.", "test.")},
            ${entry(1051, "backtube-v1051-source.zip")}]"""
        assertNull(BacktubeReleases.latest(feed, personal))
    }

    @Test
    fun `invalid update metadata cannot become an install candidate`() {
        for (entry in listOf(
            entry(1050).replace("https://github.com/", "https://github.com.example.org/"),
            entry(1050).replace("/backtube/releases", "/other/releases"),
            entry(1050).replace("sha256:", "md5:"),
            entry(1050).replace(sha, "1234"),
            entry(1050, size = -1),
            entry(1050, size = MAX_APK_BYTES + 1)
        )) {
            assertThrows(IOException::class.java) { BacktubeReleases.latest("[$entry]", personal) }
        }
        assertThrows(IOException::class.java) { BacktubeReleases.latest("not json", personal) }
    }

    @Test
    fun `only follows https redirects to GitHub release storage`() {
        for (host in listOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")) {
            assertEquals("https://$host/x", BacktubeReleases.redirect("https://$host/x").toString())
        }
        for (url in listOf(
            "https://release-assets.githubusercontent.com.evil.example/x",
            "http://objects.githubusercontent.com/x",
            "https://github.com@other.example/x",
            "https://objects.githubusercontent.com:8080/x",
            "file:///tmp/app.apk"
        )) {
            assertThrows(IOException::class.java) { BacktubeReleases.redirect(url) }
        }
    }

    @Test
    fun `download must exactly match published bytes and digest`() {
        val release = BacktubeReleases.latest("[${entry(1049)}]", personal)
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        copyApk(apk.inputStream(), output, release) { progress.add(it) }
        assertEquals(100, progress.last())
        assertEquals(String(apk), output.toString())
        for (bad in listOf(apk.copyOf(apk.size - 1), apk + 42.toByte(), apk.reversedArray())) {
            assertThrows(IOException::class.java) {
                copyApk(bad.inputStream(), ByteArrayOutputStream(), release) {}
            }
        }
    }

    @Test
    fun `local file works without metadata and cannot be empty or exceed limit`() {
        val output = ByteArrayOutputStream()
        copyApk(apk.inputStream(), output, null) {}
        assertEquals(String(apk), output.toString())
        assertThrows(IOException::class.java) { copyApk(byteArrayOf().inputStream(), output, null) {} }
        assertThrows(IOException::class.java) { copyApk(apk.inputStream(), output, null, 3L) {} }
    }

    private fun entry(
        code: Int,
        file: String = "backtube-v$code-personal-release.apk",
        size: Long = apk.size.toLong(),
        prerelease: Boolean = false,
        draft: Boolean = false
    ): String {
        val tag = "v0.29.1-backtube.$code"
        val url = "https://github.com/wnswlfhvkr-code/backtube/releases/download/$tag/$file"
        return """{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,
            "assets":[{"name":"$file","state":"uploaded","size":$size,
            "digest":"sha256:$sha","browser_download_url":"$url"}]}"""
    }
}
