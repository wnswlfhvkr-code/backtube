package org.schabi.newpipe.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.schabi.newpipe.extractor.ServiceList.YouTube;

import org.junit.Test;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.stream.ContentAvailability;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.TestScheduler;

public class YoutubeChannelVideoTitlesTest {
    private static final String URL = "https://www.youtube.com/channel/UCabc/videos";
    private static final String VIDEO_A = "abc123DEF45";
    private static final String VIDEO_B = "abc123DEF46";

    @Test
    public void koreanOverlayIsSpecificToYoutubeAndVideos() {
        final Localization korean = new Localization("ko", "KR");
        assertTrue(YoutubeChannelVideoTitles.isKoreanVideosTab(YouTube.getServiceId(),
                handler(ChannelTabs.VIDEOS), korean));
        assertFalse(YoutubeChannelVideoTitles.isKoreanVideosTab(YouTube.getServiceId(),
                handler(ChannelTabs.SHORTS), korean));
        assertFalse(YoutubeChannelVideoTitles.isKoreanVideosTab(YouTube.getServiceId(),
                handler(ChannelTabs.VIDEOS), Localization.DEFAULT));
        assertFalse(YoutubeChannelVideoTitles.isKoreanVideosTab(-1,
                handler(ChannelTabs.VIDEOS), korean));
    }

    @Test
    public void firstPageUpdatesExactIdWithoutMutatingOriginalOrItsMetadata() {
        final StreamInfoItem matched = item(VIDEO_A, "English title");
        matched.setDuration(644);
        matched.setViewCount(565000);
        matched.setTextualUploadDate("2 weeks ago");
        matched.setUploaderName("Uploader");
        matched.setUploaderVerified(true);
        matched.setShortFormContent(true);
        matched.setContentAvailability(ContentAvailability.AVAILABLE);
        final StreamInfoItem unmatched = item(VIDEO_B, "Unmatched");
        final ChannelTabInfo baseline = new ChannelTabInfo(
                YouTube.getServiceId(), handler(ChannelTabs.VIDEOS));
        baseline.setRelatedItems(List.of(unmatched, matched));
        baseline.setNextPage(new Page("https://www.youtube.com/next"));
        baseline.addError(new IOException("baseline metadata warning"));

        final ChannelTabInfo result = YoutubeChannelVideoTitles.withFirstPageTitles(baseline,
                Map.of(VIDEO_A, "한국어 제목", "abc123DEF99", "not listed"));
        final StreamInfoItem localized = (StreamInfoItem) result.getRelatedItems().get(1);
        assertSame(unmatched, result.getRelatedItems().get(0));
        assertEquals("English title", matched.getName());
        assertEquals("한국어 제목", localized.getName());
        assertEquals(matched.getUrl(), localized.getUrl());
        assertEquals(matched.getDuration(), localized.getDuration());
        assertEquals(matched.getViewCount(), localized.getViewCount());
        assertEquals(matched.getTextualUploadDate(), localized.getTextualUploadDate());
        assertEquals(matched.getUploaderName(), localized.getUploaderName());
        assertEquals(matched.getContentAvailability(), localized.getContentAvailability());
        assertTrue(localized.isUploaderVerified());
        assertTrue(localized.isShortFormContent());
        assertSame(baseline.getNextPage(), result.getNextPage());
        assertEquals(baseline.getErrors(), result.getErrors());
    }

    @Test
    public void continuationAndTimeoutKeepBaselinePageAndErrors() {
        final StreamInfoItem source = item(VIDEO_A, "English second page");
        final InfoItemsPage<InfoItem> baseline = new InfoItemsPage<>(List.of(source),
                new Page("https://www.youtube.com/next"), List.of(new IOException("baseline")));
        final InfoItemsPage<InfoItem> result = YoutubeChannelVideoTitles.withContinuationTitles(
                baseline, Map.of(VIDEO_A, "둘째 페이지"));
        assertSame(baseline.getNextPage(), result.getNextPage());
        assertSame(baseline.getErrors(), result.getErrors());
        assertEquals("둘째 페이지", result.getItems().get(0).getName());

        final TestScheduler timer = new TestScheduler();
        final var pending = YoutubeChannelVideoTitles.optionalTitles(
                Single.<Map<String, String>>never(), timer)
                .map(titles -> YoutubeChannelVideoTitles.withContinuationTitles(baseline, titles))
                .test();
        pending.assertNoValues();
        timer.advanceTimeBy(3, TimeUnit.SECONDS);
        pending.assertResult(baseline);
        YoutubeChannelVideoTitles.optionalTitles(Single.error(new IOException()), timer)
                .map(titles -> YoutubeChannelVideoTitles.withContinuationTitles(baseline, titles))
                .test().assertResult(baseline);
    }

    private static ListLinkHandler handler(final String tab) {
        return new ListLinkHandler(URL, URL, "UCabc", List.of(tab), "");
    }

    private static StreamInfoItem item(final String id, final String title) {
        return new StreamInfoItem(YouTube.getServiceId(), "https://www.youtube.com/watch?v=" + id,
                title, StreamType.VIDEO_STREAM);
    }
}
