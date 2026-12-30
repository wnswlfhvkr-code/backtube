package org.schabi.newpipe.util;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;
import com.grack.nanojson.JsonWriter;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Reads only video IDs and titles from a localized YouTube Videos-tab response. */
final class YoutubeChannelTitlePayload {
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");

    private YoutubeChannelTitlePayload() {
    }

    static Map<String, String> firstPage(final JsonObject response) {
        final Map<String, String> result = new HashMap<>();
        final JsonArray tabs = response.getObject("contents")
                .getObject("twoColumnBrowseResultsRenderer").getArray("tabs");
        tabs.streamAsJsonObjects().forEach(entry -> {
            final JsonObject tab = entry.getObject("tabRenderer");
            final String url = tab.getObject("endpoint").getObject("commandMetadata")
                    .getObject("webCommandMetadata").getString("url", "");
            if (url.endsWith("/videos")) {
                final JsonObject content = tab.getObject("content");
                collect(content.getObject("richGridRenderer").getArray("contents"), result);
                collect(content.getObject("sectionListRenderer").getArray("contents"), result);
            }
        });
        return result;
    }

    static Map<String, String> continuation(final JsonObject response) {
        final Map<String, String> result = new HashMap<>();
        response.getArray("onResponseReceivedActions").streamAsJsonObjects()
                .forEach(action -> collect(action.getObject("appendContinuationItemsAction")
                        .getArray("continuationItems"), result));
        return result;
    }

    static byte[] localizedContinuation(final byte[] originalBody, final String language)
            throws JsonParserException {
        final JsonObject payload = JsonParser.object().from(
                new String(originalBody, StandardCharsets.UTF_8));
        final JsonObject client = payload.getObject("context").getObject("client");
        if (!client.has("hl") || payload.getString("continuation", "").isEmpty()) {
            return null;
        }
        client.put("hl", language);
        return JsonWriter.string(payload).getBytes(StandardCharsets.UTF_8);
    }

    private static void collect(final JsonArray items, final Map<String, String> result) {
        if (items.isEmpty()) {
            return;
        }
        items.streamAsJsonObjects().forEach(item -> {
            final JsonObject content = item.getObject("richItemRenderer").getObject("content");
            final JsonObject video = content.getObject("videoRenderer");
            final JsonObject gridVideo = item.getObject("gridVideoRenderer");
            final JsonObject directVideo = item.getObject("videoRenderer");
            putVideoTitle(video, result);
            putVideoTitle(gridVideo, result);
            putVideoTitle(directVideo, result);
            putLockupTitle(content.getObject("lockupViewModel"), result);
            putLockupTitle(item.getObject("lockupViewModel"), result);
            // Older tab payloads nest the videos in section/grid structures.
            collect(item.getObject("itemSectionRenderer").getArray("contents"), result);
            collect(item.getObject("gridRenderer").getArray("items"), result);
        });
    }

    private static void putLockupTitle(final JsonObject video, final Map<String, String> result) {
        if ("LOCKUP_CONTENT_TYPE_VIDEO".equals(video.getString("contentType"))) {
            put(video.getString("contentId"), video.getObject("metadata")
                    .getObject("lockupMetadataViewModel").getObject("title").getString("content"),
                    result);
        }
    }

    private static void putVideoTitle(final JsonObject video, final Map<String, String> result) {
        final String id = video.getString("videoId");
        if (id == null) {
            return;
        }
        final JsonObject title = video.getObject("title");
        final String simpleText = title.getString("simpleText");
        if (simpleText != null) {
            put(id, simpleText, result);
            return;
        }
        final StringBuilder runs = new StringBuilder();
        title.getArray("runs").streamAsJsonObjects()
                .forEach(run -> runs.append(run.getString("text", "")));
        put(id, runs.toString(), result);
    }

    private static void put(final String id, final String title, final Map<String, String> result) {
        if (id != null && title != null && !title.isBlank() && VIDEO_ID.matcher(id).matches()) {
            result.putIfAbsent(id, title);
        }
    }
}
