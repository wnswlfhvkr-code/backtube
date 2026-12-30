package org.schabi.newpipe.settings.tabs;

import org.junit.Test;
import org.schabi.newpipe.extractor.ServiceList;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class KioskMenuTest {
    @Test
    public void installedExtractorLeavesLiveInTheYoutubeDrawer() throws Exception {
        final var service = ServiceList.YouTube;
        final Map<Integer, Tab.KioskTab> entries = KioskMenu.entries(
                service.getServiceId(), service.getKioskList().getAvailableKiosks());
        assertEquals(List.of(new Tab.KioskTab(0, "live")), new ArrayList<>(entries.values()));
        assertEquals("live", service.getKioskList().getDefaultKioskId());
    }

    @Test
    public void menuIdsKeepTheirOriginalServiceAndKioskAfterFiltering() {
        final List<String> ids = new ArrayList<>(
                List.of("trending_music", "live", "Trending", "other"));
        final Map<Integer, Tab.KioskTab> youtube = KioskMenu.entries(0, ids);
        final Map<Integer, Tab.KioskTab> other = KioskMenu.entries(3, ids);
        ids.clear();
        assertEquals(2, youtube.size());
        assertTrue(youtube.keySet().stream().allMatch(id -> id < -7));
        assertEquals(List.of(new Tab.KioskTab(0, "live"), new Tab.KioskTab(0, "other")),
                new ArrayList<>(youtube.values()));
        assertEquals(4, other.size());
        assertTrue(other.containsValue(new Tab.KioskTab(3, "Trending")));
        assertFalse(other.containsValue(new Tab.KioskTab(0, "live")));
    }
}
