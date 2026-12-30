package org.schabi.newpipe.fragments.list.popular

import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonParserException
import java.io.IOException
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.DateWrapper
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

internal data class PopularPage(
    val updatedAt: Instant,
    val videos: List<StreamInfoItem>,
    val partial: Boolean
)

/** Public KR mostPopular metadata in xAtlaz Trending Pages order. Never forward extractor cookies. */
internal object PopularVideos {
    private const val URL = "https://trending.subdownload.com/data/latest/youtube/KR.json"
    private const val MAX_BYTES = 1024L * 1024
    private const val MAX_ITEMS = 500
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val channelId = Regex("UC[A-Za-z0-9_-]{22}")
    val client: Call.Factory by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun newCall(calls: Call.Factory): Call {
        val request = Request.Builder().url(URL).header("Accept", "application/json").build()
        return calls.newCall(request)
    }

    fun load(call: Call, now: Instant = Instant.now()): PopularPage {
        call.execute().use { response ->
            if (response.code != 200) throw IOException("Chart HTTP ${response.code}")
            val source = response.body.source()
            if (source.request(MAX_BYTES + 1)) throw IOException("Chart too large")
            return parse(source.readUtf8(), now)
        }
    }

    fun parse(json: String, now: Instant): PopularPage {
        val chart = try {
            JsonParser.`object`().from(json)
        } catch (e: JsonParserException) {
            throw IOException(e)
        }
        if (chart["source"] != "youtube" || chart["country"] != "KR") throw IOException("Wrong chart")
        val updated = timestamp(chart.getString("updated_at")) ?: throw IOException("Missing chart date")
        val age = Duration.between(updated, now)
        if (age > Duration.ofDays(3) || age < Duration.ofHours(-1)) throw IOException("Invalid chart date")
        val rows = chart.getArray("items", null) ?: throw IOException("Missing chart items")
        val count = chart["count"] as? Int ?: throw IOException("Missing chart count")
        if (count !in 0..MAX_ITEMS || rows.size > MAX_ITEMS) throw IOException("Invalid chart size")
        if (rows.isEmpty() && count == 0) return PopularPage(updated, emptyList(), false)

        // A bad row must not hide the rest of the chart. Do not rank by total view count.
        val ranked = sortedMapOf<Int, StreamInfoItem>()
        for (row in rows.filterIsInstance<JsonObject>()) {
            val rank = row["rank"] as? Int ?: continue
            if (rank !in 1..MAX_ITEMS || rank in ranked) continue
            ranked[rank] = video(row) ?: continue
        }
        val videos = ranked.values.distinctBy { it.url }
        if (videos.isEmpty()) throw IOException("No valid chart entries")
        return PopularPage(updated, videos, videos.size != count || videos.size != rows.size)
    }

    private fun video(row: JsonObject): StreamInfoItem? {
        val extra = row.getObject("extra", null) ?: return null
        val id = extra.getString("id")?.takeIf(videoId::matches) ?: return null
        val url = "https://www.youtube.com/watch?v=$id"
        if (row["url"] != url) return null
        val title = row.getString("title")?.trim()?.takeIf { it.length in 1..300 } ?: return null
        val channel = row.getString("channel")?.trim()?.takeIf { it.length in 1..200 } ?: return null
        return StreamInfoItem(ServiceList.YouTube.serviceId, url, title, StreamType.VIDEO_STREAM).apply {
            uploaderName = channel
            extra.getString("channel_id")?.takeIf(channelId::matches)?.let {
                uploaderUrl = "https://www.youtube.com/channel/$it"
            }
            viewCount = row.getLong("metric_value", -1L).coerceAtLeast(-1)
            duration = durationSeconds(extra.getString("duration"))
            timestamp(row.getString("published_at"))?.let { uploadDate = DateWrapper(it) }
            // Do not use arbitrary image or channel URLs from third-party JSON.
            thumbnails = listOf(Image("https://i.ytimg.com/vi/$id/hqdefault.jpg", 360, 480, Image.ResolutionLevel.MEDIUM))
        }
    }

    private fun timestamp(value: String?): Instant? = try {
        value?.let { OffsetDateTime.parse(it).toInstant() }
    } catch (_: DateTimeException) {
        null
    }

    private fun durationSeconds(value: String?): Long = try {
        value?.let { Duration.parse(it).seconds }?.takeIf { it > 0 } ?: -1L
    } catch (_: DateTimeException) {
        -1L
    } catch (_: ArithmeticException) {
        -1L
    }
}
