package org.schabi.newpipe.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;

public class YoutubeChannelTitlePayloadTest {
    private static final String VIDEO_ID = "abc123DEF45";

    @Test
    public void doesNotTakeTitleFromOtherTabsOrNonVideoLockups() throws Exception {
        final String lockup = """
                {"richItemRenderer":{"content":{"lockupViewModel":{
                  "contentId":"abc123DEF45","contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
                  "metadata":{"lockupMetadataViewModel":{"title":{"content":"한국어 제목"}}}
                }}}}
                """;
        final String json = """
                {"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
                  {"tabRenderer":{"endpoint":{"commandMetadata":{"webCommandMetadata":
                    {"url":"/@example/shorts"}}},"content":{"richGridRenderer":{"contents":[%s]}}}},
                  {"tabRenderer":{"endpoint":{"commandMetadata":{"webCommandMetadata":
                    {"url":"/@example/videos"}}},"content":{"richGridRenderer":{
                        "contents":[%s,%s]}}}}
                ]}}}
                """.formatted(lockup.replace("한국어 제목", "wrong tab"),
                lockup.replace("LOCKUP_CONTENT_TYPE_VIDEO", "LOCKUP_CONTENT_TYPE_PLAYLIST"),
                lockup);
        assertEquals(Map.of(VIDEO_ID, "한국어 제목"),
                YoutubeChannelTitlePayload.firstPage(parse(json)));
    }

    @Test
    public void takesOnlyNamedVideosFromTheContinuationAppend() throws Exception {
        final String json = """
                {"onResponseReceivedActions":[{"appendContinuationItemsAction":
                  {"continuationItems":[{"richItemRenderer":{"content":{"videoRenderer":{
                  "videoId":"abc123DEF45","title":{"runs":[{"text":"둘째 "},{"text":"페이지"}]}
                  }}}},{"gridVideoRenderer":{"videoId":"abc123DEF46","title":{"simpleText":" "}}},
                  {"videoRenderer":{"videoId":"invalid","title":{"simpleText":"ignored"}}}]}}
                ],"unrelated":{"videoRenderer":{"videoId":"abc123DEF46",
                  "title":{"simpleText":"outside append"}}}}
                """;
        assertEquals(Map.of(VIDEO_ID, "둘째 페이지"),
                YoutubeChannelTitlePayload.continuation(parse(json)));
    }

    @Test
    public void continuationRequestChangesOnlyLocaleAndDoesNotMutateTheSource() throws Exception {
        final String data = """
                {"context":{"client":{"hl":"en-GB","gl":"KR","visitorData":"fixture"}},
                "continuation":"token","futureField":true}
                """;
        final byte[] original = data.getBytes(StandardCharsets.UTF_8);
        final byte[] patched = YoutubeChannelTitlePayload.localizedContinuation(original, "ko");
        assertNotNull(patched);
        final JsonObject body = parse(new String(patched, StandardCharsets.UTF_8));
        assertEquals("ko", body.getObject("context").getObject("client").getString("hl"));
        body.getObject("context").getObject("client").put("hl", "en-GB");
        assertEquals(parse(data), body);
        assertEquals(data, new String(original, StandardCharsets.UTF_8));
        assertNull(YoutubeChannelTitlePayload.localizedContinuation(
                "{}".getBytes(StandardCharsets.UTF_8), "ko"));
    }

    private static JsonObject parse(final String json) throws Exception {
        return JsonParser.object().from(json);
    }
}
