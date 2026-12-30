package org.schabi.newpipe.offline;

import android.content.Context;

import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import org.schabi.newpipe.R;
import org.schabi.newpipe.database.LocalItem;
import org.schabi.newpipe.database.playlist.PlaylistStreamEntry;
import org.schabi.newpipe.database.stream.StreamStatisticsEntry;
import org.schabi.newpipe.database.stream.model.StreamEntity;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.player.playqueue.OfflinePlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.SinglePlayQueue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Saved media in history and playlists. These rows can outlive the user's saved files. */
public final class OfflineStreamList {
    private OfflineStreamList() { }

    /** Resolve the current shelf once per database result, never per view binding.
     * @param context application context
     * @param rows history or playlist snapshot, including any deleted saves
     * @param <T> row type
     * @return the same display rows without writing back to the database
     */
    @WorkerThread
    public static <T extends LocalItem> List<T> prepare(final Context context, final List<T> rows) {
        OfflineLibrary library = null;
        boolean attempted = false;
        for (final LocalItem row : rows) {
            final StreamEntity stream = streamOf(row);
            if (stream == null || !OfflineStore.isLocalUrl(stream.getUrl())) {
                continue;
            }
            // A database thumbnail can refer to a deleted file or another installation.
            stream.setThumbnailUrl(null);
            if (!attempted) {
                attempted = true;
                try {
                    final OfflineLibrary current = OfflineLibrary.get(context);
                    current.store().refresh();
                    library = current;
                } catch (final IOException | SecurityException ignored) {
                    // Leave the history and playlist editable if storage cannot be read.
                }
            }
            if (library == null) {
                continue;
            }
            final OfflineStore store = library.store();
            final OfflineStore.Entry saved = store.savedEntry(stream.getUrl());
            if (saved == null) {
                continue;
            }
            final var images = OfflineThumbnailFiles.images(store, saved);
            if (!images.isEmpty()) {
                stream.setThumbnailUrl(images.get(0).getUrl());
            }
            if (row instanceof PlaylistStreamEntry && stream.getDuration() <= 0) {
                final long seconds = library.readyDurationSeconds(saved);
                if (seconds > 0) {
                    stream.setDuration(seconds);
                }
            }
        }
        return rows;
    }

    @Nullable
    private static StreamEntity streamOf(final LocalItem row) {
        if (row instanceof PlaylistStreamEntry entry) {
            return entry.getStreamEntity();
        }
        if (row instanceof StreamStatisticsEntry entry) {
            return entry.getStreamEntity();
        }
        return null;
    }

    public static String label(final Context context, final String url) {
        return context.getString(OfflineLibrary.isUnavailable(url)
                ? R.string.offline_unavailable : R.string.offline_saved_file);
    }

    public static boolean isSavedRow(final LocalItem row) {
        final StreamEntity stream = streamOf(row);
        return stream != null && OfflineStore.isLocalUrl(stream.getUrl());
    }

    /** Keep duplicates and the position of the selected occurrence when skipping missing media.
     * @param rows displayed rows in their current order
     * @param start selected playlist occurrence or null for play all
     * @return the playable snapshot, empty if the selected occurrence disappeared
     */
    public static PlayQueue queue(final List<LocalItem> rows,
                                  @Nullable final PlaylistStreamEntry start) {
        final List<StreamInfoItem> items = new ArrayList<>(rows.size());
        boolean localOnly = true;
        int index = start == null ? 0 : -1;
        for (final LocalItem row : rows) {
            final StreamEntity stream = streamOf(row);
            if (stream == null || OfflineLibrary.isUnavailable(stream.getUrl())) {
                continue;
            }
            if (start != null && row instanceof PlaylistStreamEntry entry
                    && start.getJoinIndex() == entry.getJoinIndex()
                    && start.getStreamId() == entry.getStreamId()
                    && start.getStreamEntity().getUrl().equals(stream.getUrl())) {
                index = items.size();
            }
            localOnly &= OfflineStore.isLocalUrl(stream.getUrl());
            items.add(stream.toStreamInfoItem());
        }
        if (index < 0) {
            return new SinglePlayQueue(List.of(), 0);
        }
        return localOnly ? new OfflinePlayQueue(items, index) : new SinglePlayQueue(items, index);
    }
}
