package org.schabi.newpipe.fragments.list.popular

import java.io.IOException
import java.time.Instant
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.ServiceList

class PopularVideosTest {
    private val now = Instant.parse("2026-12-30T12:00:00Z")

    private fun row(rank: Int, id: String, views: Long = 100) = """
        {"rank":$rank,"title":"Clip $rank","url":"https://www.youtube.com/watch?v=$id",
         "channel":"Test channel","image":"https://example.invalid/untrusted",
         "metric_value":$views,"published_at":"2026-12-29T03:15:00Z",
         "extra":{"id":"$id","duration":"PT1H2M3S","channel_id":"UC0123456789012345678901"}}
    """.trimIndent()

    private fun chart(vararg rows: String) = """
        {"source":"youtube","country":"KR","updated_at":"2026-12-30T07:00:00+00:00",
         "count":${rows.size},"items":[${rows.joinToString()}]}
    """.trimIndent()

    @Test
    fun usesProviderRankAndCanonicalYouTubeLinksOnly() {
        val page = PopularVideos.parse(chart(row(2, "bbbbbbbbbbb", 12345678901), row(1, "aaaaaaaaa_-", 5)), now)
        assertFalse(page.partial)
        assertEquals(Instant.parse("2026-12-30T07:00:00Z"), page.updatedAt)
        assertEquals(listOf("Clip 1", "Clip 2"), page.videos.map { it.name })
        val video = page.videos.first()
        assertEquals(ServiceList.YouTube.serviceId, video.serviceId)
        assertEquals("https://www.youtube.com/watch?v=aaaaaaaaa_-", video.url)
        assertEquals("https://i.ytimg.com/vi/aaaaaaaaa_-/hqdefault.jpg", video.thumbnails.single().url)
        assertEquals("https://www.youtube.com/channel/UC0123456789012345678901", video.uploaderUrl)
        assertEquals("Test channel", video.uploaderName)
        assertEquals(3723L, video.duration)
        assertEquals(5L, video.viewCount)
        assertEquals(12345678901L, page.videos.last().viewCount)
        assertEquals(Instant.parse("2026-12-29T03:15:00Z"), video.uploadDate!!.offsetDateTime().toInstant())
    }

    @Test
    fun skipsOnlyBrokenAndRepeatedEntriesAndSignalsPartialData() {
        val page = PopularVideos.parse(
            chart(
                row(1, "aaaaaaaaaaa"),
                "null",
                row(3, "aaaaaaaaaaa"),
                row(4, "invalid"),
                row(5, "bbbbbbbbbbb").replace("www.youtube.com", "example.invalid"),
                row(6, "ccccccccccc").replace("v=ccccccccccc", "v=ddddddddddd"),
                row(7, "eeeeeeeeeee").replace("Clip 7", "  "),
                row(8, "fffffffffff").replace("PT1H2M3S", "missing"),
                row(8, "ggggggggggg"),
                row(0, "hhhhhhhhhhh")
            ),
            now
        )
        assertTrue(page.partial)
        assertEquals(listOf("Clip 1", "Clip 8"), page.videos.map { it.name })
        assertEquals(-1L, page.videos.last().duration)
    }

    @Test
    fun distinguishesNoResultsFromInvalidOrOldSnapshots() {
        val empty = chart()
        assertTrue(PopularVideos.parse(empty, now).videos.isEmpty())
        val invalid = listOf(
            "not json",
            "{}",
            empty.replace("KR", "US"),
            empty.replace("youtube", "web"),
            empty.replace("2026-12-30", "2026-10-01"),
            empty.replace("2026-12-30", "2027-01-01"),
            empty.replace("[]", "{}"),
            empty.replace("\"count\":0", "\"count\":1"),
            chart(row(1, "bad-id"))
        )
        for (json in invalid) {
            assertThrows(IOException::class.java) { PopularVideos.parse(json, now) }
        }
    }

    @Test
    fun requestsOnlyTheFixedPublicChartAndBoundsTheResponse() {
        fun load(code: Int, body: String): PopularPage {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                assertEquals("https://trending.subdownload.com/data/latest/youtube/KR.json", request.url.toString())
                assertEquals(setOf("Accept"), request.headers.names())
                Response.Builder().request(request).code(code).protocol(Protocol.HTTP_1_1)
                    .message("Test").body(body.toResponseBody()).build()
            }.build()
            return PopularVideos.load(PopularVideos.newCall(client), now)
        }
        assertEquals(1, load(200, chart(row(1, "aaaaaaaaaaa"))).videos.size)
        for (status in listOf(206, 302, 403, 429, 503)) {
            assertThrows(IOException::class.java) { load(status, chart()) }
        }
        assertThrows(IOException::class.java) { load(200, chart() + " ".repeat(1024 * 1024)) }
    }
}
