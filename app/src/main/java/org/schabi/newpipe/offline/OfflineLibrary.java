package org.schabi.newpipe.offline;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.FileDataSource;
import com.google.android.exoplayer2.upstream.TransferListener;

import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.player.playqueue.PlayQueueItem;
import org.schabi.newpipe.player.playqueue.OfflinePlayQueue;
import org.schabi.newpipe.player.playqueue.PlayQueue;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Application-owned local copy jobs. Never opens HTTP or invokes a service extractor. */
public final class OfflineLibrary {
    private static final String STORAGE_PREFERENCES = "offline_storage";
    private static final String STORAGE_LIMIT_MB = "limit_mb";
    private static volatile OfflineLibrary instance;
    private final OfflineStore store;
    private final SharedPreferences storagePreferences;
    private final ExecutorService copier = Executors.newSingleThreadExecutor();
    private final Set<String> jobs = ConcurrentHashMap.newKeySet();
    // A retry replaces the entry object, even if the new file has the same ID and size.
    private final Map<OfflineStore.Entry, Long> durations =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final Context context;

    private OfflineLibrary(final Context context) throws IOException {
        this.context = context.getApplicationContext();
        storagePreferences = this.context.getSharedPreferences(STORAGE_PREFERENCES,
                Context.MODE_PRIVATE);
        store = new OfflineStore(new File(this.context.getFilesDir(), "offline"), readLimitBytes());
    }

    private long readLimitBytes() {
        try {
            final int limitMb = storagePreferences.getInt(STORAGE_LIMIT_MB, 0);
            if (limitMb > 0) {
                return limitMb * OfflineStore.BYTES_PER_MB;
            }
        } catch (final ClassCastException ignored) {
            // A mistyped restored preference must not prevent access to existing media.
        }
        return OfflineStore.DEFAULT_LIMIT;
    }

    public static synchronized OfflineLibrary get(final Context context) throws IOException {
        if (instance == null) {
            instance = new OfflineLibrary(context);
        }
        return instance;
    }

    public OfflineStore store() {
        return store;
    }

    /**
     * Check the last loaded shelf without doing disk I/O while binding a row or opening a menu.
     * @param url playback identity of a history or playlist entry
     * @return true only for local identities with no ready copy
     */
    public static boolean isUnavailable(@Nullable final String url) {
        final OfflineLibrary library = instance;
        return OfflineStore.isLocalUrl(url)
                && (library == null || library.store.savedEntry(url) == null);
    }

    /**
     * Resolve a link for a user-initiated share or browser action without loading media.
     * @param url playback identity, which must stay local for saved items
     * @return the original web page if known, never a saved file or import URI
     */
    public static Optional<String> externalUrl(@Nullable final String url) {
        if (!OfflineStore.isLocalUrl(url)) {
            return Optional.ofNullable(url).filter(value -> !value.isEmpty());
        }
        final OfflineLibrary library = instance;
        final OfflineStore.Entry entry = library == null ? null : library.store.savedEntry(url);
        if (entry == null || entry.origin.isEmpty()) {
            return Optional.empty();
        }
        try {
            final URI page = URI.create(entry.origin);
            if (page.getHost() != null && page.getRawUserInfo() == null
                    && ("https".equalsIgnoreCase(page.getScheme())
                    || "http".equalsIgnoreCase(page.getScheme()))) {
                return Optional.of(entry.origin);
            }
        } catch (final IllegalArgumentException ignored) {
            // Some older imports have no valid web origin.
        }
        return Optional.empty();
    }

    int storageLimitMb() {
        return (int) (store.limitBytes() / OfflineStore.BYTES_PER_MB);
    }

    synchronized void setStorageLimitMb(final int megabytes) {
        store.setLimitBytes(megabytes * OfflineStore.BYTES_PER_MB);
        storagePreferences.edit().putInt(STORAGE_LIMIT_MB, megabytes).apply();
    }

    /** A saved queue needs a surface even when an audio item comes before its video.
     * @param queue the requested playback snapshot
     * @return whether every item is local and at least one is video
     */
    public static boolean isVideoQueue(@Nullable final PlayQueue queue) {
        return queue != null && !queue.isEmpty()
                && queue.getStreams().stream().allMatch(item ->
                        OfflineStore.isLocalUrl(item.getUrl()))
                && queue.getStreams().stream().anyMatch(item ->
                        item.getStreamType() == StreamType.VIDEO_STREAM);
    }

    public boolean isCopying(final String id) {
        return jobs.contains(id);
    }

    public boolean isCapacityFailure(final String id) {
        return store.isCapacityFailure(id);
    }

    public synchronized OfflineStore.Entry beginDownload(final String title, final String origin,
                                                         final int serviceId, final String mime,
                                                         final long estimatedBytes)
            throws IOException {
        final OfflineStore.Entry entry = store.beginDownload(title, origin, serviceId, mime,
                estimatedBytes);
        if (!"giga".equals(entry.source) && !jobs.contains(entry.id)
                && (entry.state == OfflineStore.State.FAILED
                || entry.state == OfflineStore.State.INTERRUPTED)) {
            return store.handoffDownload(entry.id, mime);
        }
        return entry;
    }

    public synchronized OfflineStore.Entry importUri(final Uri uri, final String title,
                                                      final String origin,
                                        final int serviceId, final String mime) throws IOException {
        requireLocal(uri);
        final OfflineStore.Entry entry = store.create(title, origin, serviceId,
                uri.toString(), mime);
        if (!"giga".equals(entry.source)) {
            retry(entry.id);
        }
        return entry;
    }

    public synchronized void retry(final String id) throws IOException {
        final OfflineStore.Entry entry = store.get(id);
        if (entry == null || entry.state == OfflineStore.State.READY || !jobs.add(id)) {
            return;
        }
        final Uri uri = Uri.parse(entry.source);
        try {
            requireLocal(uri);
            if (!store.prepareRetry(id)) {
                jobs.remove(id);
                return;
            }
        } catch (final IOException error) {
            jobs.remove(id);
            throw error;
        }
        copier.execute(() -> {
            try {
                final OfflineStore.Entry current = store.get(id);
                if (current == null || current.state == OfflineStore.State.INTERRUPTED) {
                    return;
                }
                final InputStream input = context.getContentResolver().openInputStream(uri);
                if (input == null) {
                    throw new IOException("Local file unavailable");
                }
                store.copy(id, input);
                OfflineSaveNotifications.clearFailure(context, id);
                OfflineSaveNotifications.showSaved(context, current.title);
            } catch (final IOException | SecurityException error) {
                if (error instanceof OfflineStore.StorageFullException && isCapacityFailure(id)) {
                    OfflineSaveNotifications.showFailure(context, id, true);
                }
                try {
                    store.fail(id);
                } catch (final IOException ignored) {
                    // A durable interrupted record is retained if storage itself is unavailable.
                }
            } finally {
                jobs.remove(id);
            }
        });
    }

    private static void requireLocal(final Uri uri) throws IOException {
        if (!"content".equals(uri.getScheme()) && !"file".equals(uri.getScheme())) {
            throw new IOException("Choose an existing local media file");
        }
    }

    @WorkerThread
    public OfflinePlayQueue queue(final OfflineStore.Entry entry) {
        final long duration = durationSeconds(entry.serviceId, entry.localUrl());
        return new OfflinePlayQueue(List.of(savedItem(entry, duration)), 0);
    }

    private StreamInfoItem savedItem(final OfflineStore.Entry entry, final long duration) {
        final boolean video = OfflineThumbnailFiles.isVideo(entry);
        final StreamInfoItem item = new StreamInfoItem(entry.serviceId, entry.localUrl(),
                entry.title, video ? StreamType.VIDEO_STREAM : StreamType.AUDIO_STREAM);
        item.setUploaderName(context.getString(video
                ? R.string.offline_video_copy : R.string.offline_audio_copy));
        item.setThumbnails(OfflineThumbnailFiles.images(store, entry));
        item.setDuration(duration);
        return item;
    }

    /**
     * Best-effort local metadata, also usable for playlists saved before duration was supplied.
     * @param serviceId stream service
     * @param url internal saved identity
     * @return duration in seconds, or -1 when metadata is unavailable
     */
    @WorkerThread
    public long durationSeconds(final int serviceId, final String url) {
        if (!OfflineStore.isLocalUrl(url)) {
            return -1;
        }
        try {
            return readyDurationSeconds(requireSavedEntry(serviceId, url));
        } catch (final IOException ignored) {
            return -1;
        }
    }

    @WorkerThread
    long readyDurationSeconds(final OfflineStore.Entry entry) {
        final Long cached = durations.get(entry);
        if (cached != null) {
            return cached;
        }
        final long seconds = OfflineMediaDuration.readSeconds(store.file(entry));
        if (seconds > 0) {
            durations.put(entry, seconds);
        }
        return seconds;
    }

    @WorkerThread
    public OfflinePlayQueue queueAll() throws IOException {
        return savedQueue(null);
    }

    /** Build a fresh finite subset in current shelf order; an empty request stays empty.
     * @param selectedIds saved entry identities, never remote URLs or row positions
     * @return a local-only snapshot containing available requested saves
     * @throws IOException when the shelf itself cannot be read
     */
    @WorkerThread
    public OfflinePlayQueue queueSelected(final List<String> selectedIds) throws IOException {
        return savedQueue(new HashSet<>(selectedIds));
    }

    private OfflinePlayQueue savedQueue(@Nullable final Set<String> requested) throws IOException {
        final Map<OfflineStore.Entry, StreamInfoItem> prepared = new HashMap<>();
        // File opens, thumbnail reads and codec probes must not block the shelf or active writers.
        for (final OfflineStore.Entry entry : store.list()) {
            if (entry.state != OfflineStore.State.READY
                    || requested != null && !requested.contains(entry.id)) {
                continue;
            }
            try (FileInputStream source = new FileInputStream(store.file(entry))) {
                if (source.getChannel().size() != entry.bytes) {
                    continue;
                }
            } catch (final IOException | SecurityException ignored) {
                continue;
            }
            prepared.put(entry, savedItem(entry, readyDurationSeconds(entry)));
        }
        // Keep the latest shelf order and omit any entry replaced or removed during preparation.
        final List<StreamInfoItem> items = new ArrayList<>(prepared.size());
        for (final OfflineStore.Entry entry : store.list()) {
            final StreamInfoItem item = prepared.get(entry);
            if (item != null) {
                items.add(item);
            }
        }
        return new OfflinePlayQueue(items, 0);
    }

    /**
     * Resolve an internal identity from owned saved metadata, never its original web URL.
     * @param serviceId caller's service selection; the saved identity remains authoritative
     * @param url saved internal identity
     * @return metadata from the owned copy
     */
    @WorkerThread
    public StreamInfo streamInfo(final int serviceId, final String url) throws IOException {
        final OfflineStore.Entry entry = requireSavedEntry(serviceId, url);
        return new OfflineMediaTag(queue(entry).getItem(), store)
                .getMaybeStreamInfo().orElseThrow();
    }

    @WorkerThread
    public OfflinePlayQueue queueFor(final int serviceId, final String url) throws IOException {
        return queue(requireSavedEntry(serviceId, url));
    }

    private OfflineStore.Entry requireSavedEntry(final int serviceId, final String url)
            throws IOException {
        if (!OfflineStore.isLocalUrl(url)) {
            throw new IOException("Saved identity required");
        }
        final OfflineStore.Entry entry = store.find(serviceId, url);
        if (entry == null || !store.file(entry).canRead()) {
            throw new IOException("Saved copy unavailable");
        }
        return entry;
    }

    @Nullable
    public MediaSource source(final PlayQueueItem item) throws IOException {
        return source(item, tag -> { });
    }

    @Nullable
    public MediaSource source(final PlayQueueItem item,
            final java.util.function.Consumer<OfflineMediaTag> artworkReady) throws IOException {
        // An origin match describes the saved entry; it does not request saved playback.
        if (!OfflineStore.isLocalUrl(item.getUrl())) {
            return null;
        }
        final OfflineStore.Entry entry = store.find(item.getServiceId(), item.getUrl());
        if (entry == null) {
            return null;
        }
        final OfflineMediaTag tag = new OfflineMediaTag(item, store);
        OfflineThumbnails.schedule(context, store, entry, images -> {
            if (!images.isEmpty()) {
                tag.updateArtwork(images);
                artworkReady.accept(tag);
            }
        });
        return new ProgressiveMediaSource.Factory(() -> new SavedFileSource(store, entry.id))
                .createMediaSource(tag.asMediaItem().buildUpon()
                        .setUri(Uri.fromFile(store.file(entry))).setMimeType(entry.mime).build());
    }

    /** Keep a deleted file alive until ExoPlayer releases its reader. */
    private static final class SavedFileSource implements DataSource {
        private final OfflineStore store;
        private final String id;
        private final FileDataSource delegate = new FileDataSource();
        private boolean retained;

        SavedFileSource(final OfflineStore store, final String id) {
            this.store = store;
            this.id = id;
        }

        @Override public void addTransferListener(final TransferListener listener) {
            delegate.addTransferListener(listener);
        }

        @Override public long open(final DataSpec dataSpec) throws IOException {
            store.retain(id);
            retained = true;
            try {
                return delegate.open(dataSpec);
            } catch (final IOException error) {
                close();
                throw error;
            }
        }

        @Override public int read(final byte[] buffer, final int offset, final int length)
                throws IOException {
            return delegate.read(buffer, offset, length);
        }

        @Nullable @Override public Uri getUri() {
            return delegate.getUri();
        }

        @Override public void close() throws IOException {
            try {
                delegate.close();
            } finally {
                if (retained) {
                    retained = false;
                    store.release(id);
                }
            }
        }
    }
}
