package org.schabi.newpipe.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.schabi.newpipe.database.LocalItem;
import org.schabi.newpipe.database.playlist.PlaylistStreamEntry;
import org.schabi.newpipe.database.stream.StreamStatisticsEntry;
import org.schabi.newpipe.database.stream.model.StreamEntity;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.local.BaseLocalListFragment;
import org.schabi.newpipe.local.LocalItemListAdapter;
import org.schabi.newpipe.local.history.StatisticsPlaylistFragment;
import org.schabi.newpipe.local.playlist.ExportPlaylistKt;
import org.schabi.newpipe.local.playlist.LocalPlaylistFragment;
import org.schabi.newpipe.local.playlist.PlayListShareMode;
import org.schabi.newpipe.player.playqueue.OfflinePlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.util.SparseItemUtil;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/** Real history and playlist queues, with isolated saved media and no network. */
public class OfflineListPlaybackTest {
    private static final String ONLINE = "https://example.invalid/watch?v=another";
    private static final String PAGE = "https://www.youtube.com/watch?v=10000000000";
    private static final String REMOVED = "backtube-offline:removed";
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private final Context context = mock(Context.class);
    private OfflineStore store;
    private OfflineStore.Entry saved;

    @Before
    public void setUp() throws Exception {
        clearLibrary();
        when(context.getApplicationContext()).thenReturn(context);
        OfflineTestStorage.attachTo(context, temporary.getRoot());
        store = OfflineLibrary.get(context).store();
        saved = store.create("Saved", PAGE, 0, "content://generated/save", "audio/mpeg");
        store.copy(saved.id, new ByteArrayInputStream(new byte[]{1, 2, 3}));
    }

    @After
    public void clearLibrary() throws Exception {
        final Field instance = OfflineLibrary.class.getDeclaredField("instance");
        instance.setAccessible(true);
        instance.set(null, null);
    }

    @Test
    public void coldHistoryUsesOnlyCurrentAppArtworkAndKeepsOnlineRows() throws Exception {
        final File image = OfflineThumbnailFiles.file(store, store.get(saved.id));
        assertTrue(image.getParentFile().mkdirs());
        Files.write(image.toPath(), new byte[]{8, 7, 6});
        final List<StreamStatisticsEntry> rows = new ArrayList<>();
        for (final String url : List.of(saved.localUrl(), REMOVED, ONLINE)) {
            final StreamEntity row = stream(url);
            row.setThumbnailUrl(url.equals(ONLINE) ? ONLINE : "file:///other-installation.jpg");
            rows.add(new StreamStatisticsEntry(row, 123, rows.size(), OffsetDateTime.now(), 1));
        }
        clearLibrary();
        assertSame(rows, OfflineStreamList.prepare(context, rows));
        assertEquals(image.toURI().toString(), rows.get(0).getStreamEntity().getThumbnailUrl());
        assertEquals(123, rows.get(0).getProgressMillis());
        assertNull(rows.get(1).getStreamEntity().getThumbnailUrl());
        assertEquals(ONLINE, rows.get(2).getStreamEntity().getThumbnailUrl());
        assertEquals(PAGE, OfflineLibrary.externalUrl(saved.localUrl()).orElseThrow());
        Files.delete(store.file(saved).toPath());
        OfflineStreamList.prepare(context, rows);
        assertNull(rows.get(0).getStreamEntity().getThumbnailUrl());
        assertTrue(OfflineLibrary.isUnavailable(saved.localUrl()));
        assertEquals(3, rows.size());
    }

    @Test
    public void historySkipsRemovedFilesButKeepsTheRowsAndOnlineOriginal() throws Exception {
        final StatisticsPlaylistFragment history = new StatisticsPlaylistFragment();
        final ArrayList<LocalItem> rows = new ArrayList<>();
        for (final String url : List.of(REMOVED, saved.localUrl(), PAGE)) {
            rows.add(new StreamStatisticsEntry(stream(url), 12, rows.size(),
                    OffsetDateTime.now(), 1));
        }
        attach(history, rows);
        assertEquals(List.of(saved.localUrl(), PAGE), urls(history.getPlayQueue()));
        store.delete(saved.id);
        assertEquals(List.of(PAGE), urls(history.getPlayQueue()));
        assertEquals(3, rows.size());
    }

    @Test
    public void startHereKeepsItsIndexAcrossMissingAndRepeatedSaves() throws Exception {
        final LocalPlaylistFragment playlist = new LocalPlaylistFragment();
        final PlaylistStreamEntry start = entry(saved.localUrl(), 4);
        final ArrayList<LocalItem> rows = new ArrayList<>(List.of(
                entry(REMOVED, 0), entry(saved.localUrl(), 1), entry(ONLINE, 2),
                entry(REMOVED, 3), start, entry(ONLINE, 5)));
        attach(playlist, rows);
        final Method at = LocalPlaylistFragment.class.getDeclaredMethod("getPlayQueueStartingAt",
                PlaylistStreamEntry.class);
        at.setAccessible(true);
        final PlayQueue queue = (PlayQueue) at.invoke(playlist, start);
        assertEquals(List.of(saved.localUrl(), ONLINE, saved.localUrl(), ONLINE), urls(queue));
        assertEquals(2, queue.getIndex());
        assertEquals(6, rows.size());
        store.delete(saved.id);
        assertTrue(((PlayQueue) at.invoke(playlist, start)).isEmpty());
        assertEquals(List.of(ONLINE, ONLINE), urls(playlist.getPlayQueue()));
    }

    @Test
    public void localOnlyPlaylistKeepsOfflineQueueSemanticsAndCanBecomeEmpty() throws Exception {
        final LocalPlaylistFragment playlist = new LocalPlaylistFragment();
        attach(playlist, new ArrayList<>(List.of(entry(REMOVED, 0), entry(saved.localUrl(), 1))));
        final PlayQueue queue = playlist.getPlayQueue();
        assertEquals(List.of(saved.localUrl()), urls(queue));
        assertTrue(queue instanceof OfflinePlayQueue);
        store.delete(saved.id);
        assertTrue(playlist.getPlayQueue().isEmpty());
    }

    @Test
    public void shareUsesOriginalForAllFormatsButStopsAfterDeletion() throws Exception {
        final List<PlaylistStreamEntry> rows = List.of(entry(REMOVED, 0),
                entry(saved.localUrl(), 1), entry(ONLINE, 2));
        assertEquals(PAGE + "\n" + ONLINE,
                ExportPlaylistKt.export(PlayListShareMode.JUST_URLS, rows, context));
        assertEquals("https://www.youtube.com/watch_videos?video_ids=10000000000",
                ExportPlaylistKt.export(PlayListShareMode.YOUTUBE_TEMP_PLAYLIST, rows, context));
        store.delete(saved.id);
        assertEquals(ONLINE, ExportPlaylistKt.export(PlayListShareMode.JUST_URLS, rows, context));
    }

    @Test
    public void noUploaderOrDurationNeededToStartASavedItem() {
        final List<PlayQueue> results = new ArrayList<>();
        SparseItemUtil.fetchItemInfoIfSparse(context, stream(saved.localUrl()).toStreamInfoItem(),
                results::add);
        assertEquals(1, results.size());
        assertEquals(List.of(saved.localUrl()), urls(results.get(0)));
    }

    @Test
    public void popupAndBackgroundFromOneSavedRowKeepTheOfflineQueue() throws Exception {
        final List<PlayQueue> results = new ArrayList<>();
        SparseItemUtil.fetchItemInfoIfSparse(context, stream(saved.localUrl()).toStreamInfoItem(),
                results::add);
        final PlayQueue queue = results.get(0);
        assertTrue("saved playback should keep its offline queue", queue.isOfflineOnly());
        final StreamInfoItem online = stream(ONLINE).toStreamInfoItem();
        online.setDuration(60);
        online.setUploaderUrl(ONLINE);
        SparseItemUtil.fetchItemInfoIfSparse(context, online, results::add);
        assertEquals(List.of(ONLINE), urls(results.get(1)));
        queue.append(results.get(1).getStreams());
        assertEquals(List.of(saved.localUrl()), urls(queue));
        store.delete(saved.id);
        assertTrue(((OfflinePlayQueue) queue).pruneUnavailable(store, true));
        assertTrue(queue.isEmpty());
    }

    private static StreamEntity stream(final String url) {
        final StreamInfoItem item = new StreamInfoItem(0, url, "Example", StreamType.AUDIO_STREAM);
        item.setUploaderName("Uploader");
        return new StreamEntity(item);
    }

    private static PlaylistStreamEntry entry(final String url, final int index) {
        return new PlaylistStreamEntry(stream(url), 0, index, index);
    }

    private static List<String> urls(final PlayQueue queue) {
        return queue.getStreams().stream().map(PlayQueueItem::getUrl).toList();
    }

    private static void attach(final BaseLocalListFragment<?, ?> fragment,
                               final ArrayList<LocalItem> items) throws Exception {
        final LocalItemListAdapter adapter = mock(LocalItemListAdapter.class);
        when(adapter.getItemsList()).thenReturn(items);
        final Field field = BaseLocalListFragment.class.getDeclaredField("itemListAdapter");
        field.setAccessible(true);
        field.set(fragment, adapter);
    }
}
