package org.schabi.newpipe.settings.tabs;

import org.schabi.newpipe.extractor.ServiceList;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** One policy for the drawer, the home page editor and previously saved tabs. */
public final class KioskMenu {
    private static final Set<String> YOUTUBE_CHARTS = Set.of("Trending", "trending_music",
            "trending_gaming", "trending_movies_and_shows", "trending_podcasts_episodes");
    private static final int FIRST_MENU_ID = -100;

    private KioskMenu() { }

    public static boolean isYoutubeChart(final int serviceId, final String id) {
        return serviceId == ServiceList.YouTube.getServiceId() && YOUTUBE_CHARTS.contains(id);
    }

    // Capture both parts of the destination when creating each menu item.
    public static Map<Integer, Tab.KioskTab> entries(final int serviceId,
                                                     final Iterable<String> kiosks) {
        final Map<Integer, Tab.KioskTab> result = new LinkedHashMap<>();
        for (final String id : kiosks) {
            if (!isYoutubeChart(serviceId, id)) {
                result.put(FIRST_MENU_ID - result.size(), new Tab.KioskTab(serviceId, id));
            }
        }
        return result;
    }
}
