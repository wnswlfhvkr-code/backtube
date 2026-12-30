package org.schabi.newpipe.settings.tabs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;
import static java.util.Objects.requireNonNull;

import com.grack.nanojson.JsonArray;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class TabsJsonHelperTest {
    private static final String JSON_TABS_ARRAY_KEY = "tabs";
    private static final String JSON_TAB_ID_KEY = "tab_id";

    @Test
    public void testEmptyAndNullRead() throws TabsJsonHelper.InvalidJsonException {
        final List<Tab> defaultTabs = TabsJsonHelper.getDefaultTabs();

        final String emptyTabsJson = "{\"" + JSON_TABS_ARRAY_KEY + "\":[]}";
        List<Tab> items = TabsJsonHelper.getTabsFromJson(emptyTabsJson);
        assertEquals(items, defaultTabs);

        final String nullSource = null;
        items = TabsJsonHelper.getTabsFromJson(nullSource);
        assertEquals(items, defaultTabs);
    }

    @Test
    public void testDefaultTabsStartWithHistoryAndPlaylistBookmarks() {
        final List<Tab> defaultTabs = TabsJsonHelper.getDefaultTabs();

        assertEquals(3, defaultTabs.size());
        assertTrue(defaultTabs.get(0) instanceof Tab.HistoryTab);
        assertTrue(defaultTabs.get(1) instanceof Tab.BookmarksTab);
        assertEquals(10, defaultTabs.get(2).getTabId());
    }

    @Test
    public void importedYoutubeChartsBecomeOneTabAtTheFirstPosition() throws Exception {
        final String original = "{\"tabs\":["
                + "{\"tab_id\":3},"
                + "{\"tab_id\":5,\"service_id\":0,\"kiosk_id\":\"trending_gaming\"},"
                + "{\"tab_id\":5,\"service_id\":3,\"kiosk_id\":\"Trending\"},"
                + "{\"tab_id\":5,\"service_id\":0,\"kiosk_id\":\"Trending\"},"
                + "{\"tab_id\":5,\"service_id\":0,\"kiosk_id\":\"live\"},"
                + "{\"tab_id\":10},{\"tab_id\":4},{\"tab_id\":10}]}";
        final List<Tab> tabs = TabsJsonHelper.getTabsFromJson(original);
        assertEquals(5, tabs.size());
        assertEquals(new Tab.BookmarksTab(), tabs.get(0));
        assertEquals(10, tabs.get(1).getTabId());
        assertEquals(new Tab.KioskTab(3, "Trending"), tabs.get(2));
        assertEquals(new Tab.KioskTab(0, "live"), tabs.get(3));
        assertEquals(new Tab.HistoryTab(), tabs.get(4));
        assertEquals(tabs, TabsJsonHelper.getTabsFromJson(TabsJsonHelper.getJsonToSave(tabs)));
    }

    @Test
    public void allFormerYoutubeChartsRoundTripAsPopularVideosOnly() throws Exception {
        for (final String id : List.of("Trending", "trending_music", "trending_gaming",
                "trending_movies_and_shows", "trending_podcasts_episodes")) {
            final Tab.KioskTab old = new Tab.KioskTab(0, id);
            final String saved = TabsJsonHelper.getJsonToSave(List.of(old, old));
            final List<Tab> loaded = TabsJsonHelper.getTabsFromJson(saved);
            assertEquals(id, 1, loaded.size());
            assertEquals(id, 10, loaded.get(0).getTabId());
            assertEquals(TabsJsonHelper.getJsonToSave(loaded), saved);
        }
    }

    @Test
    public void manualLayoutAndNonYoutubeServicesAreUntouched() throws Exception {
        final List<Tab> custom = List.of(new Tab.KioskTab(3, "Trending"),
                new Tab.ChannelTab(2, "https://fixture.invalid/channel", "Channel"),
                new Tab.DefaultKioskTab(), new Tab.PlaylistTab(3_000_000_000L, "Saved"),
                new Tab.KioskTab(0, "live"), new Tab.KioskTab(1, "trending_music"));
        assertEquals(custom, TabsJsonHelper.getTabsFromJson(TabsJsonHelper.getJsonToSave(custom)));
        final List<Tab> afterRemoval = List.of(new Tab.HistoryTab(), new Tab.BookmarksTab());
        assertEquals(afterRemoval,
                TabsJsonHelper.getTabsFromJson(TabsJsonHelper.getJsonToSave(afterRemoval)));
    }

    @Test
    public void testInvalidIdRead() throws TabsJsonHelper.InvalidJsonException {
        final int blankTabId = Tab.Type.BLANK.getTabId();
        final String emptyTabsJson = "{\"" + JSON_TABS_ARRAY_KEY + "\":["
                + "{\"" + JSON_TAB_ID_KEY + "\":" + blankTabId + "},"
                + "{\"" + JSON_TAB_ID_KEY + "\":" + 12345678 + "}" + "]}";
        final List<Tab> items = TabsJsonHelper.getTabsFromJson(emptyTabsJson);

        assertEquals("Should ignore the tab with invalid id", 1, items.size());
        assertEquals(blankTabId, items.get(0).getTabId());
    }

    @Test
    public void testInvalidRead() {
        final List<String> invalidList = Arrays.asList(
                "{\"notTabsArray\":[]}",
                "{invalidJSON]}",
                "{}"
        );

        for (final String invalidContent : invalidList) {
            try {
                TabsJsonHelper.getTabsFromJson(invalidContent);

                fail("didn't throw exception");
            } catch (final Exception e) {
                final boolean isExpectedException =
                        e instanceof TabsJsonHelper.InvalidJsonException;
                assertTrue("\"" + e.getClass().getSimpleName()
                        + "\" is not the expected exception", isExpectedException);
            }
        }
    }

    @Test
    public void testEmptyAndNullSave() throws JsonParserException {
        final List<Tab> emptyList = Collections.emptyList();
        String returnedJson = TabsJsonHelper.getJsonToSave(emptyList);
        assertTrue(isTabsArrayEmpty(returnedJson));

        final List<Tab> nullList = null;
        returnedJson = TabsJsonHelper.getJsonToSave(nullList);
        assertTrue(isTabsArrayEmpty(returnedJson));
    }

    private boolean isTabsArrayEmpty(final String returnedJson) throws JsonParserException {
        final JsonObject jsonObject = JsonParser.object().from(returnedJson);
        assertTrue(jsonObject.containsKey(JSON_TABS_ARRAY_KEY));
        return jsonObject.getArray(JSON_TABS_ARRAY_KEY).isEmpty();
    }

    @Test
    public void testSaveAndReading() throws JsonParserException {
        // Saving
        final Tab.BlankTab blankTab = new Tab.BlankTab();
        final Tab.DefaultKioskTab defaultKioskTab = new Tab.DefaultKioskTab();
        final Tab.SubscriptionsTab subscriptionsTab = new Tab.SubscriptionsTab();
        final Tab.ChannelTab channelTab = new Tab.ChannelTab(
                666, "https://example.org", "testName");
        final Tab.KioskTab kioskTab = new Tab.KioskTab(123, "trending_key");
        final Tab.FeedGroupTab feedGroupTab = new Tab.FeedGroupTab(
                1L, "x", 123);

        final List<Tab> tabs = Arrays.asList(
                blankTab, defaultKioskTab, subscriptionsTab, channelTab, kioskTab, feedGroupTab);
        final String returnedJson = TabsJsonHelper.getJsonToSave(tabs);

        // Reading
        final JsonObject jsonObject = JsonParser.object().from(returnedJson);
        assertTrue(jsonObject.containsKey(JSON_TABS_ARRAY_KEY));
        final JsonArray tabsFromArray = jsonObject.getArray(JSON_TABS_ARRAY_KEY);

        assertEquals(tabs.size(), tabsFromArray.size());

        final Tab.BlankTab blankTabFromReturnedJson = requireNonNull((Tab.BlankTab) Tab.from(
                (JsonObject) tabsFromArray.get(0)));
        assertEquals(blankTab.getTabId(), blankTabFromReturnedJson.getTabId());

        final Tab.DefaultKioskTab defaultKioskTabFromReturnedJson = requireNonNull(
                (Tab.DefaultKioskTab) Tab.from((JsonObject) tabsFromArray.get(1)));
        assertEquals(defaultKioskTab.getTabId(), defaultKioskTabFromReturnedJson.getTabId());

        final Tab.SubscriptionsTab subscriptionsTabFromReturnedJson = requireNonNull(
                (Tab.SubscriptionsTab) Tab.from((JsonObject) tabsFromArray.get(2)));
        assertEquals(subscriptionsTab.getTabId(), subscriptionsTabFromReturnedJson.getTabId());

        final Tab.ChannelTab channelTabFromReturnedJson = requireNonNull((Tab.ChannelTab) Tab.from(
                (JsonObject) tabsFromArray.get(3)));
        assertEquals(channelTab.getTabId(), channelTabFromReturnedJson.getTabId());
        assertEquals(channelTab.getChannelServiceId(),
                channelTabFromReturnedJson.getChannelServiceId());
        assertEquals(channelTab.getChannelUrl(), channelTabFromReturnedJson.getChannelUrl());
        assertEquals(channelTab.getChannelName(), channelTabFromReturnedJson.getChannelName());

        final Tab.KioskTab kioskTabFromReturnedJson = requireNonNull((Tab.KioskTab) Tab.from(
                (JsonObject) tabsFromArray.get(4)));
        assertEquals(kioskTab.getTabId(), kioskTabFromReturnedJson.getTabId());
        assertEquals(kioskTab.getKioskServiceId(), kioskTabFromReturnedJson.getKioskServiceId());
        assertEquals(kioskTab.getKioskId(), kioskTabFromReturnedJson.getKioskId());

        final Tab.FeedGroupTab grpTabFromReturnedJson = requireNonNull(
                (Tab.FeedGroupTab) Tab.from((JsonObject) tabsFromArray.get(5)
                ));
        assertEquals(feedGroupTab.getTabId(), grpTabFromReturnedJson.getTabId());
        assertEquals(feedGroupTab.getFeedGroupId(), grpTabFromReturnedJson.getFeedGroupId());
        assertEquals(feedGroupTab.getIconId(), grpTabFromReturnedJson.getIconId());
        assertEquals(feedGroupTab.getFeedGroupName(), grpTabFromReturnedJson.getFeedGroupName());
    }

    @Test
    public void localPlaylistIdsAboveIntRangeRoundTripThroughNanojson() throws Exception {
        final List<Tab> expected = List.of(
                new Tab.PlaylistTab(3_000_000_000L, "large local"),
                new Tab.PlaylistTab(Long.MAX_VALUE, "largest local"),
                new Tab.PlaylistTab(7, "https://fixture.invalid/playlist", "remote")
        );
        final String saved = TabsJsonHelper.getJsonToSave(expected);
        final List<Tab> restored = TabsJsonHelper.getTabsFromJson(saved);
        assertEquals(expected, restored);
        assertEquals(3_000_000_000L, ((Tab.PlaylistTab) restored.get(0)).getPlaylistId());
        assertEquals(Long.MAX_VALUE, ((Tab.PlaylistTab) restored.get(1)).getPlaylistId());
    }

    @Test
    public void malformedTabsAndPlaylistEnumUseCheckedFallbackBoundary() {
        for (final String json : List.of(
                "{\"tabs\":null}",
                "{\"tabs\":7}",
                "{\"tabs\":\"not-array\"}",
                "{\"tabs\":[{\"tab_id\":8,\"playlist_type\":\"NOT_A_KIND\"}]}")
        ) {
            assertThrows(TabsJsonHelper.InvalidJsonException.class,
                    () -> TabsJsonHelper.getTabsFromJson(json));
        }
    }
}
