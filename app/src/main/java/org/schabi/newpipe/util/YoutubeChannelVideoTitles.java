package org.schabi.newpipe.util;

import static org.schabi.newpipe.extractor.ServiceList.YouTube;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.DISABLE_PRETTY_PRINT_PARAMETER;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.YOUTUBEI_V1_URL;

import com.grack.nanojson.JsonWriter;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper;
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeStreamLinkHandlerFactory;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * Overlays provider-supplied Korean titles on the visible YouTube Videos tab only. Keep
 * the primary extractor request in its supported locale so counts, dates, and paging stay intact.
 */
public final class YoutubeChannelVideoTitles {
    private static final Localization KOREAN = new Localization("ko");
    // Mirrors the Videos tab request in the pinned NewPipe Extractor.
    private static final String VIDEOS_TAB_PARAMS = "EgZ2aWRlb3PyBgQKAjoA";
    private static final Pattern CHANNEL_ID = Pattern.compile("UC[A-Za-z0-9_-]{22}");
    private static final long TITLE_TIMEOUT_SECONDS = 3;

    private YoutubeChannelVideoTitles() {
    }

    public static Single<ChannelTabInfo> applyToFirstPage(final int serviceId,
            final ListLinkHandler tab, final Single<ChannelTabInfo> baseline) {
        if (!usesKoreanTitles(serviceId, tab)) {
            return baseline;
        }
        final String id = tab.getId().startsWith("channel/")
                ? tab.getId().substring("channel/".length()) : tab.getId();
        if (!CHANNEL_ID.matcher(id).matches()) {
            return baseline;
        }
        final ContentCountry country = YouTube.getContentCountry();
        return Single.zip(baseline.subscribeOn(Schedulers.io()), fallbackTitles(() -> {
            final byte[] body = JsonWriter.string(YoutubeParsingHelper.prepareDesktopJsonBuilder(
                            KOREAN, country)
                    .value("browseId", id)
                    .value("params", VIDEOS_TAB_PARAMS)
                    .done()).getBytes(StandardCharsets.UTF_8);
            return YoutubeChannelTitlePayload.firstPage(
                    YoutubeParsingHelper.getJsonPostResponse("browse", body, KOREAN));
        }), YoutubeChannelVideoTitles::withFirstPageTitles);
    }

    public static Single<InfoItemsPage<InfoItem>> applyToContinuation(final int serviceId,
            final ListLinkHandler tab, final Page page,
            final Single<InfoItemsPage<InfoItem>> baseline) {
        if (!usesKoreanTitles(serviceId, tab)
                || page == null || !(YOUTUBEI_V1_URL + "browse?" + DISABLE_PRETTY_PRINT_PARAMETER)
                        .equals(page.getUrl())) {
            return baseline;
        }
        final byte[] body = page.getBody();
        if (body == null) {
            return baseline;
        }
        return Single.zip(baseline.subscribeOn(Schedulers.io()), fallbackTitles(() -> {
            final byte[] localizedBody = YoutubeChannelTitlePayload.localizedContinuation(
                    body, KOREAN.getLocalizationCode());
            if (localizedBody == null) {
                return Map.of();
            }
            return YoutubeChannelTitlePayload.continuation(
                    YoutubeParsingHelper.getJsonPostResponse("browse", localizedBody, KOREAN));
        }), YoutubeChannelVideoTitles::withContinuationTitles);
    }

    public static boolean usesKoreanTitles(final int serviceId, final ListLinkHandler tab) {
        return isKoreanVideosTab(serviceId, tab, NewPipe.getPreferredLocalization());
    }

    static boolean isKoreanVideosTab(final int serviceId, final ListLinkHandler tab,
                                     final Localization preferred) {
        return serviceId == YouTube.getServiceId() && tab != null && preferred != null
                && "ko".equals(preferred.getLanguageCode())
                && tab.getContentFilters().equals(List.of(ChannelTabs.VIDEOS))
                && "".equals(tab.getSortFilter());
    }

    private static Single<Map<String, String>> fallbackTitles(
            final Callable<Map<String, String>> request) {
        return optionalTitles(Single.fromCallable(request).subscribeOn(Schedulers.io()),
                Schedulers.computation());
    }

    static Single<Map<String, String>> optionalTitles(final Single<Map<String, String>> lookup,
                                                       final Scheduler timer) {
        // This optional parallel request must not turn a usable list into an error screen.
        return lookup.timeout(TITLE_TIMEOUT_SECONDS, TimeUnit.SECONDS, timer)
                .onErrorReturnItem(Map.of());
    }

    static ChannelTabInfo withFirstPageTitles(final ChannelTabInfo baseline,
                                               final Map<String, String> titles) {
        final List<InfoItem> source = baseline.getRelatedItems();
        final List<InfoItem> localized = withTitles(source, titles);
        if (source == localized) {
            return baseline;
        }
        // The baseline may have come from the shared cache. Do not mutate it.
        final ChannelTabInfo result = new ChannelTabInfo(baseline.getServiceId(),
                new ListLinkHandler(baseline.getOriginalUrl(), baseline.getUrl(), baseline.getId(),
                        baseline.getContentFilters(), baseline.getSortFilter()));
        result.setRelatedItems(localized);
        result.setNextPage(baseline.getNextPage());
        result.addAllErrors(baseline.getErrors());
        return result;
    }

    static InfoItemsPage<InfoItem> withContinuationTitles(final InfoItemsPage<InfoItem> baseline,
                                                         final Map<String, String> titles) {
        final List<InfoItem> source = baseline.getItems();
        final List<InfoItem> localized = withTitles(source, titles);
        return source == localized ? baseline
                : new InfoItemsPage<>(localized, baseline.getNextPage(), baseline.getErrors());
    }

    private static List<InfoItem> withTitles(final List<InfoItem> source,
                                             final Map<String, String> titles) {
        if (source == null || titles.isEmpty()) {
            return source;
        }
        List<InfoItem> localized = source;
        for (int i = 0; i < source.size(); i++) {
            if (!(source.get(i) instanceof StreamInfoItem stream)
                    || stream.getServiceId() != YouTube.getServiceId()
                    || stream.getUrl() == null) {
                continue;
            }
            final String id;
            try {
                id = YoutubeStreamLinkHandlerFactory.getInstance().getId(stream.getUrl());
            } catch (final ParsingException ignored) {
                continue;
            }
            final String title = titles.get(id);
            if (title != null && !title.equals(stream.getName())) {
                if (localized == source) {
                    localized = new ArrayList<>(source);
                }
                localized.set(i, renamed(stream, title));
            }
        }
        return localized;
    }

    private static StreamInfoItem renamed(final StreamInfoItem stream, final String title) {
        final StreamInfoItem copy = new StreamInfoItem(stream.getServiceId(), stream.getUrl(),
                title, stream.getStreamType());
        copy.setUploaderName(stream.getUploaderName());
        copy.setUploaderUrl(stream.getUploaderUrl());
        copy.setUploaderAvatars(stream.getUploaderAvatars());
        copy.setUploaderVerified(stream.isUploaderVerified());
        copy.setShortDescription(stream.getShortDescription());
        copy.setTextualUploadDate(stream.getTextualUploadDate());
        copy.setUploadDate(stream.getUploadDate());
        copy.setViewCount(stream.getViewCount());
        copy.setDuration(stream.getDuration());
        copy.setThumbnails(stream.getThumbnails());
        copy.setShortFormContent(stream.isShortFormContent());
        copy.setContentAvailability(stream.getContentAvailability());
        return copy;
    }
}
