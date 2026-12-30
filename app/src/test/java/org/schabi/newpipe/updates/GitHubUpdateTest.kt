package org.schabi.newpipe.updates

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class GitHubUpdateTest {
    private val api = "https://api.github.com/repos/wnswlfhvkr-code/backtube/releases?per_page=30"
    private val repo = "https://github.com/wnswlfhvkr-code/backtube/releases"
    private val bytes = "Test update".toByteArray()

    private fun release(code: Int, channel: UpdateChannel): String {
        val name = channel.fileName(code)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
        val tag = "v0.29.1-backtube.$code"
        return """[{"tag_name":"$tag","draft":false,"prerelease":false,
            "assets":[{"name":"$name","state":"uploaded","size":${bytes.size},"digest":"sha256:$digest",
            "browser_download_url":"$repo/download/$tag/$name"}]}]"""
    }

    private fun client(handle: (Request, Response.Builder) -> Response.Builder) = UpdateClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .message("Test").code(200).body("[]".toResponseBody())
            handle(request, response).build()
        }.build()
    )

    @Test
    fun findsMatchingSignedChannelAcrossPagesAndDownloadsFromGithubStorage() {
        val asset = "$repo/download/v0.29.1-backtube.1054/backtube-1054-update-test.apk"
        val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/example"
        val visited = mutableListOf<String>()
        val client = client { request, response ->
            val url = request.url.toString()
            visited.add(url)
            when (url) {
                api -> response.header("Link", """<https://example.invalid/p2>; rel="next", <$api>; rel="last"""")
                    .body(release(1080, UpdateChannel.PERSONAL).toResponseBody())

                "$api&page=2" -> response.body(release(1054, UpdateChannel.TEST).toResponseBody())

                asset -> response.code(302).header("Location", cdn)

                cdn -> response.body(bytes.toResponseBody())

                else -> error("Unexpected URL $url")
            }
        }
        val release = client.check(UpdateChannel.TEST)!!
        assertEquals(1054, release.code)
        assertEquals("$repo/tag/v0.29.1-backtube.1054", release.page)
        assertEquals(asset, release.url)
        val output = ByteArrayOutputStream()
        client.download(release, output) {}
        assertArrayEquals(bytes, output.toByteArray())
        assertEquals(listOf(api, "$api&page=2", asset, cdn), visited)
    }

    @Test
    fun paginationStopsAtTheLimitAndKeepsTheLargestBuild() {
        var count = 0
        val client = client { _, response ->
            count++
            response.header("Link", """<$api&page=${count + 1}>; rel="next"""")
                .body(release(if (count == 2) 1056 else 1050, UpdateChannel.PERSONAL).toResponseBody())
        }
        assertEquals(1056, client.check(UpdateChannel.PERSONAL)?.code)
        assertEquals(5, count)
    }

    @Test
    fun distinguishesRateLimitingFromAnEmptyChannel() {
        val limited = client { _, response -> response.code(403).header("X-RateLimit-Remaining", "0") }
        assertThrows(GitHubRateLimit::class.java) { limited.check(UpdateChannel.PERSONAL) }
        val busy = client { _, response -> response.code(429) }
        assertThrows(GitHubRateLimit::class.java) { busy.check(UpdateChannel.PERSONAL) }
        val empty = client { _, response -> response }
        assertNull(empty.check(UpdateChannel.TEST))
    }
}
