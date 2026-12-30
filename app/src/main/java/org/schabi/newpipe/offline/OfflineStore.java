package org.schabi.newpipe.offline;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Set;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

/** Durable, local-only copies. The source file is never modified or deleted. */
public final class OfflineStore {
    static final long BYTES_PER_MB = 1_000_000L;
    public static final long DEFAULT_LIMIT = 500 * BYTES_PER_MB;
    public static final String LOCAL_PREFIX = "backtube-offline:";

    public static boolean isLocalUrl(final String url) {
        return url != null && url.startsWith(LOCAL_PREFIX);
    }

    // EXPIRED is read only to migrate records written by older versions.
    public enum State { IMPORTING, DOWNLOADING, READY, INTERRUPTED, FAILED, EXPIRED }

    public static final class StorageFullException extends IOException {
        public StorageFullException() {
            super("Not enough offline storage space; delete a saved item before saving more");
        }
    }

    static final class UnreadableShelfException extends IOException {
        UnreadableShelfException() {
            super("Invalid offline metadata");
        }
    }

    public static final class Entry {
        public final String id;
        public final String title;
        public final String origin;
        public final int serviceId;
        public final String source;
        public final String mime;
        public final State state;
        public final long bytes;
        final boolean storageFull;
        /** Legacy metadata field; zero means retained until explicitly deleted. */
        public final long expiresAt;

        @SuppressWarnings("ParameterNumber")
        private Entry(final String id, final String title, final String origin,
                      final int serviceId, final String source, final String mime,
                      final State state, final long bytes, final long expiresAt,
                      final boolean storageFull) {
            this.id = id;
            this.title = title;
            this.origin = origin;
            this.serviceId = serviceId;
            this.source = source;
            this.mime = mime;
            this.state = state;
            this.bytes = bytes;
            this.expiresAt = expiresAt;
            this.storageFull = state == State.FAILED && storageFull;
        }

        private Entry changed(final State next, final long length, final long expiry) {
            return new Entry(id, title, origin, serviceId, source, mime, next, length, expiry,
                    next == state && storageFull);
        }

        private Entry copyFailed(final boolean full) {
            return new Entry(id, title, origin, serviceId, source, mime,
                    state == State.INTERRUPTED ? State.INTERRUPTED : State.FAILED, 0, 0, full);
        }

        public String localUrl() {
            return LOCAL_PREFIX + id;
        }
    }

    private final File directory;
    private long limit;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, Integer> readers = new LinkedHashMap<>();
    private final Set<String> downloadClaims = new HashSet<>();
    private final Set<String> activeCopies = new HashSet<>();
    // Only ready saves are immutable. Recheck the size of every writer and retained file under
    // the same lock as each write, without scanning the whole shelf for every 64 KiB block.
    private final Set<File> variableFiles = new HashSet<>();
    private long readyBytes;
    private final Set<String> unreadableIds = new HashSet<>();
    private final Map<String, Integer> unreadablePositions = new LinkedHashMap<>();

    public OfflineStore(final File directory, final long limit) throws IOException {
        this.directory = directory;
        this.limit = limit;
        if (limit <= 0 || (!directory.isDirectory() && !directory.mkdirs())) {
            throw new IOException("Offline storage unavailable");
        }
        final File[] files = directory.listFiles();
        if (files == null) {
            throw new IOException("Cannot read offline storage");
        }
        for (final File metadata : files) {
            if (!metadata.getName().endsWith(".properties")) {
                continue;
            }
            final Properties properties = new Properties();
            try (InputStream input = new FileInputStream(metadata)) {
                properties.load(input);
                final String id = properties.getProperty("id");
                final String state = properties.getProperty("state");
                if (id == null || state == null) {
                    throw new IllegalArgumentException("Missing offline identity or state");
                }
                UUID.fromString(id);
                if (!metadata.getName().equals(id + ".properties")) {
                    throw new IllegalArgumentException("Invalid offline identity");
                }
                final Entry entry = new Entry(id, properties.getProperty("title", ""),
                        properties.getProperty("origin", ""),
                        Integer.parseInt(properties.getProperty("service", "0")),
                        properties.getProperty("source", ""),
                        properties.getProperty("mime", "application/octet-stream"),
                        State.valueOf(state),
                        Long.parseLong(properties.getProperty("bytes", "0")),
                        Long.parseLong(properties.getProperty("expires", "0")),
                        Boolean.parseBoolean(properties.getProperty("storageFull", "false")));
                entries.put(id, entry);
            } catch (final IOException | IllegalArgumentException | SecurityException error) {
                // An unreadable record must not hide other saves. Trust only the file name
                // when protecting this item's bytes, never a damaged record's claimed ID.
                final String name = metadata.getName();
                unreadableIds.add(name.substring(0, name.length() - ".properties".length()));
            }
        }
        if (entries.isEmpty() && hasUnreadableSaves()) {
            // A wholly unreadable shelf is not a new empty one. Leave every file untouched.
            throw new UnreadableShelfException();
        }
        for (final Entry entry : new ArrayList<>(entries.values())) {
            if (entry.state == State.EXPIRED) {
                // Old expiry may have run while a player still held the file open. Preserve
                // those surviving complete bytes; already removed bytes cannot be restored.
                final boolean complete = entry.bytes > 0 && file(entry).isFile()
                        && file(entry).length() == entry.bytes;
                save(entry.changed(complete ? State.READY : State.FAILED, entry.bytes, 0));
            } else if (entry.state == State.IMPORTING) {
                removeFile(part(entry.id));
                removeFile(file(entry));
                save(entry.changed(State.INTERRUPTED, 0, 0));
            } else if (entry.expiresAt != 0) {
                save(entry.changed(entry.state, entry.bytes, 0));
            }
        }
        // Only a fully read index can tell us which files were left over after a crash.
        if (!hasUnreadableSaves()) {
            for (final File candidate : files) {
                final String name = candidate.getName();
                if (name.endsWith(".new") || name.endsWith(".part")
                        || (name.endsWith(".media")
                        && !entries.containsKey(name.substring(0, name.length() - 6)))) {
                    removeFile(candidate);
                }
            }
        }
        restoreOrder();
        refresh();
    }

    boolean hasUnreadableSaves() {
        return !unreadableIds.isEmpty();
    }

    synchronized void setLimitBytes(final long bytes) {
        if (bytes <= 0) {
            throw new IllegalArgumentException("Offline storage limit must be positive");
        }
        limit = bytes;
        variableFiles.clear();
    }

    synchronized long limitBytes() {
        return limit;
    }

    synchronized void checkImportSize(final long bytes) throws StorageFullException {
        if (bytes > 0 && bytes > limit - usedBytes()) {
            throw new StorageFullException();
        }
    }

    public synchronized Entry beginDownload(final String title, final String origin,
                                            final int serviceId, final String mime)
            throws IOException {
        return beginDownload(title, origin, serviceId, mime, 0);
    }

    public synchronized Entry beginDownload(final String title, final String origin,
                                            final int serviceId, final String mime,
                                            final long estimatedBytes) throws IOException {
        final Entry existing = existingSave(serviceId, origin, "giga", mime);
        if (existing != null) {
            if ("giga".equals(existing.source) && existing.state != State.READY) {
                if (!file(existing).exists() && !file(existing).createNewFile()) {
                    throw new IOException("Cannot reopen offline download");
                }
                if (existing.state != State.DOWNLOADING) {
                    final Entry retry = existing.changed(State.DOWNLOADING,
                            file(existing).length(), 0);
                    save(retry);
                    return retry;
                }
            }
            return existing;
        }
        requireCapacity();
        if (estimatedBytes > limit - usedBytes()) {
            throw new StorageFullException();
        }
        final Entry entry = new Entry(UUID.randomUUID().toString(), title, origin, serviceId,
                "giga", mime, State.DOWNLOADING, 0, 0, false);
        if (!file(entry).createNewFile()) {
            throw new IOException("Cannot create offline download");
        }
        save(entry);
        return entry;
    }

    /**
     * Reserve dispatch before any caller can truncate or enqueue the owned output.
     * @param id owned saved entry
     * @return whether this caller acquired dispatch ownership
     */
    public synchronized boolean claimDownload(final String id) throws IOException {
        final Entry entry = require(id);
        return entry.state == State.DOWNLOADING && "giga".equals(entry.source)
                && downloadClaims.add(id);
    }

    public synchronized void releaseDownloadClaim(final String id) {
        downloadClaims.remove(id);
    }

    // A pending mission can outlive its shelf entry. Validate its identity and path under
    // the same lock as the operation, before any file API can create or remove media.
    synchronized File downloadFile(final String id, final File destination,
                                   final boolean writing) throws IOException {
        final Entry entry = require(id);
        final File owned = file(entry);
        if (!"giga".equals(entry.source) || writing && entry.state != State.DOWNLOADING
                || !owned.getCanonicalFile().equals(destination.getCanonicalFile())) {
            throw new IOException("Offline download no longer owns this file");
        }
        return owned;
    }

    public synchronized void restoreDownloadFile(final String id, final File destination)
            throws IOException {
        final File owned = downloadFile(id, destination, true);
        if (!owned.isFile() && !owned.createNewFile()) {
            throw new IOException("Cannot recover offline download");
        }
    }

    public synchronized void discardIncompleteFile(final String id, final File destination)
            throws IOException {
        removeFile(downloadFile(id, destination, true));
    }

    public synchronized void deleteDownload(final String id, final File destination)
            throws IOException {
        if (entries.containsKey(id)) {
            downloadFile(id, destination, false);
            delete(id);
        }
    }

    public synchronized void finishDownload(final String id, final File destination)
            throws IOException {
        downloadFile(id, destination, false);
        finishDownload(id);
    }

    // The library coordinates its queued/running copier before requesting this handoff.
    public synchronized Entry handoffDownload(final String id, final String mime)
            throws IOException {
        final Entry entry = require(id);
        if (activeCopies.contains(id)
                || entry.state != State.FAILED && entry.state != State.INTERRUPTED) {
            return entry;
        }
        if (!file(entry).exists() && !file(entry).createNewFile()) {
            throw new IOException("Cannot reopen offline download");
        }
        final Entry download = new Entry(entry.id, entry.title, entry.origin, entry.serviceId,
                "giga", mime, State.DOWNLOADING, file(entry).length(), 0, false);
        save(download);
        return download;
    }

    public synchronized void checkGrowth(final String id, final long targetLength)
            throws IOException {
        final Entry entry = require(id);
        if (entry.state != State.DOWNLOADING) {
            throw new IOException("Offline download removed or complete");
        }
        final File target = file(entry);
        if (targetLength < 0 || !target.isFile()) {
            throw new IOException("Invalid offline download destination");
        }
        final long growth = Math.max(0, targetLength - target.length());
        if (growth > limit - bytesDuringWrite(target)
                || growth > directory.getUsableSpace() - 1048576L) {
            throw new StorageFullException();
        }
    }

    public synchronized void finishDownload(final String id) throws IOException {
        final Entry entry = require(id);
        final long size = file(entry).length();
        if (entry.state == State.READY) {
            return;
        }
        if (entry.state != State.DOWNLOADING || size <= 0) {
            throw new IOException("Incomplete download");
        }
        if (usedBytes() > limit) {
            throw new StorageFullException();
        }
        save(entry.changed(State.READY, size, 0));
        downloadClaims.remove(id);
    }

    public synchronized Entry create(final String title, final String origin, final int serviceId,
                                     final String source, final String mime) throws IOException {
        final Entry existing = existingSave(serviceId, origin, source, mime);
        if (existing != null) {
            if (existing.state == State.FAILED || existing.state == State.INTERRUPTED) {
                final Entry retry = new Entry(existing.id, existing.title, existing.origin,
                        existing.serviceId, source, mime, existing.state, existing.bytes, 0,
                        existing.storageFull);
                save(retry);
                return retry;
            }
            return existing;
        }
        requireCapacity();
        final Entry entry = new Entry(UUID.randomUUID().toString(), title, origin, serviceId,
                source, mime, State.IMPORTING, 0, 0, false);
        save(entry);
        return entry;
    }

    /**
     * Runs off the UI thread. A retry restarts the local copy, never a network request.
     * @param id managed entry identity
     * @param input source bytes; closed on completion or failure
     */
    public void copy(final String id, final InputStream input) throws IOException {
        boolean owner = false;
        try {
            try (InputStream source = input) {
                synchronized (this) {
                    final Entry entry = require(id);
                    if (entry.state != State.IMPORTING || !activeCopies.add(id)) {
                        throw new IOException("Copy cancelled, already active or not prepared");
                    }
                    owner = true;
                    removeFile(part(id));
                    save(entry.changed(State.IMPORTING, 0, 0));
                }
                writeCopy(id, source);
            }
            // A document provider can report a transfer error on close. Publish only afterwards.
            finishCopy(id);
        } catch (final IOException | SecurityException error) {
            if (owner) {
                discardCopy(id, error instanceof StorageFullException);
            }
            throw error;
        } finally {
            if (owner) {
                synchronized (this) {
                    activeCopies.remove(id);
                }
            }
        }
    }

    private void writeCopy(final String id, final InputStream source) throws IOException {
        final File target = part(id);
        try (FileOutputStream output = new FileOutputStream(target)) {
            final byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = source.read(buffer)) != -1) {
                synchronized (this) {
                    final Entry entry = require(id);
                    if (entry.state != State.IMPORTING || Thread.currentThread().isInterrupted()) {
                        throw new IOException("Copy cancelled");
                    }
                    if (count > limit - bytesDuringWrite(target)
                            || directory.getUsableSpace() < count + 1048576L) {
                        throw new StorageFullException();
                    }
                    output.write(buffer, 0, count);
                    entries.put(id, entry.changed(State.IMPORTING, entry.bytes + count, 0));
                }
            }
            output.getFD().sync();
        }
    }

    private synchronized void finishCopy(final String id) throws IOException {
        final Entry entry = require(id);
        if (entry.state != State.IMPORTING || entry.bytes == 0
                || Thread.currentThread().isInterrupted() || part(id).length() != entry.bytes) {
            throw new IOException("Copy incomplete or empty");
        }
        if (usedBytes() > limit) {
            throw new StorageFullException();
        }
        if (!part(id).renameTo(file(entry))) {
            throw new IOException("Cannot finish offline copy");
        }
        save(entry.changed(State.READY, entry.bytes, 0));
    }

    private synchronized void discardCopy(final String id, final boolean full) throws IOException {
        removeFile(part(id));
        final Entry entry = entries.get(id);
        if (entry != null && (entry.state == State.IMPORTING || entry.state == State.INTERRUPTED)) {
            removeFile(file(entry));
            save(entry.copyFailed(full));
        }
    }

    synchronized boolean isCapacityFailure(final String id) {
        final Entry entry = entries.get(id);
        return entry != null && entry.storageFull;
    }

    public synchronized boolean prepareRetry(final String id) throws IOException {
        final Entry entry = require(id);
        if (activeCopies.contains(id) || entry.state == State.READY
                || entry.state == State.DOWNLOADING
                || "giga".equals(entry.source)) {
            return false;
        }
        removeFile(part(id));
        save(entry.changed(State.IMPORTING, 0, 0));
        return true;
    }

    public synchronized void interrupt(final String id) throws IOException {
        final Entry entry = require(id);
        if (entry.state == State.IMPORTING) {
            save(entry.changed(State.INTERRUPTED, entry.bytes, 0));
        }
    }

    public synchronized void fail(final String id) throws IOException {
        final Entry entry = entries.get(id);
        if (entry != null && entry.state != State.READY
                && entry.state != State.INTERRUPTED) {
            removeFile(part(id));
            save(entry.changed(State.FAILED, 0, 0));
            downloadClaims.remove(id);
        }
    }

    public synchronized List<Entry> list() throws IOException {
        refresh();
        return new ArrayList<>(entries.values());
    }

    /**
     * Commit a shelf move before exposing it; active player queues are independent snapshots.
     * @param id saved entry identity
     * @param offset signed movement within the shelf
     */
    public synchronized void move(final String id, final int offset) throws IOException {
        require(id);
        final List<String> order = new ArrayList<>(entries.keySet());
        final int from = order.indexOf(id);
        final int to = (int) Math.max(0, Math.min(order.size() - 1L, (long) from + offset));
        if (from == to) {
            return;
        }
        order.remove(from);
        order.add(to, id);
        persistOrder(order);
        applyOrder(order);
    }

    public synchronized Entry get(final String id) throws IOException {
        final Entry entry = entries.get(id);
        return entry == null ? null : refreshEntry(entry);
    }

    public synchronized Entry find(final int serviceId, final String url) throws IOException {
        if (isLocalUrl(url)) {
            final Entry entry = get(url.substring(LOCAL_PREFIX.length()));
            return entry != null && entry.state == State.READY && entry.localUrl().equals(url)
                    ? entry : null;
        }
        refresh();
        for (final Entry entry : entries.values()) {
            if (entry.state == State.READY && entry.serviceId == serviceId
                    && !entry.origin.isEmpty() && entry.origin.equals(url)) {
                return entry;
            }
        }
        return null;
    }

    // Menu visibility only needs the in-memory record. Playback still validates the file in find.
    synchronized Entry savedEntry(final String localUrl) {
        final Entry entry = entries.get(localUrl.substring(LOCAL_PREFIX.length()));
        return entry != null && entry.state == State.READY && entry.localUrl().equals(localUrl)
                ? entry : null;
    }

    private long bytesDuringWrite(final File target) throws IOException {
        if (!variableFiles.contains(target)) {
            variableFiles.clear();
            readyBytes = 0;
            final File[] files = directory.listFiles();
            if (files == null) {
                throw new IOException("Cannot read offline storage");
            }
            for (final File file : files) {
                final String name = file.getName();
                if (name.endsWith(".media")) {
                    final Entry entry = entries.get(name.substring(0, name.length() - 6));
                    if (entry != null && entry.state == State.READY) {
                        readyBytes += file.length();
                    } else {
                        variableFiles.add(file);
                    }
                } else if (name.endsWith(".part")) {
                    variableFiles.add(file);
                }
            }
            if (!variableFiles.contains(target)) {
                throw new IOException("Offline output unavailable");
            }
        }
        long total = readyBytes;
        for (final File file : variableFiles) {
            total += file.length();
        }
        return total;
    }

    public synchronized long usedBytes() {
        // Reconcile against disk for every allocation, summary and final registration.
        variableFiles.clear();
        long total = 0;
        final File[] files = directory.listFiles();
        if (files != null) {
            for (final File file : files) {
                if (file.getName().endsWith(".media") || file.getName().endsWith(".part")) {
                    total += file.length();
                }
            }
        }
        return total;
    }

    public File file(final Entry entry) {
        return new File(directory, entry.id + ".media");
    }

    public synchronized File retain(final String id) throws IOException {
        final Entry entry = get(id);
        if (entry == null || entry.state != State.READY) {
            throw new IOException("Offline copy unavailable");
        }
        readers.put(id, readers.getOrDefault(id, 0) + 1);
        return file(entry);
    }

    public synchronized void release(final String id) throws IOException {
        final int remaining = readers.getOrDefault(id, 1) - 1;
        if (remaining > 0) {
            readers.put(id, remaining);
        } else {
            readers.remove(id);
            final Entry entry = entries.get(id);
            if (entry == null) {
                removeFile(new File(directory, id + ".media"));
            }
        }
    }

    public synchronized void delete(final String id) throws IOException {
        final Entry entry = entries.get(id);
        if (entry == null) {
            return;
        }
        final List<String> order = new ArrayList<>(entries.keySet());
        order.remove(id);
        persistOrder(order);
        removeFile(new File(directory, id + ".properties"));
        entries.remove(id);
        variableFiles.clear();
        downloadClaims.remove(id);
        OfflineThumbnailFiles.remove(this, entry);
        removeFile(part(id));
        if (!readers.containsKey(id)) {
            removeFile(file(entry));
        }
    }

    /**
     * Uses registration identity and media-kind rules without allocating another save.
     * @param serviceId provider identity
     * @param origin original stream or owned local identity
     * @param mime requested media kind
     * @return whether a matching READY record has complete readable owned bytes
     * @throws IOException when saved metadata cannot be refreshed
     */
    public synchronized boolean hasCompletedSave(final int serviceId, final String origin,
                                                  final String mime) throws IOException {
        final Entry entry = existingSave(serviceId, origin, "giga", mime);
        return entry != null && entry.state == State.READY;
    }

    private Entry existingSave(final int serviceId, final String origin, final String source,
                                final String mime) throws IOException {
        refresh();
        final String identity = saveIdentity(serviceId, origin, source, new HashSet<>());
        if (identity.isEmpty()) {
            return null;
        }
        Entry match = null;
        for (final Entry entry : entries.values()) {
            if (entry.serviceId != serviceId || !mediaKind(entry.mime).equals(mediaKind(mime))
                    || !identity.equals(saveIdentity(entry.serviceId, entry.origin, entry.source,
                    new HashSet<>()))) {
                continue;
            }
            if (entry.state == State.READY) {
                return entry;
            }
            if (match == null || entry.state == State.IMPORTING
                    || entry.state == State.DOWNLOADING) {
                match = entry;
            }
        }
        return match;
    }

    private String saveIdentity(final int serviceId, final String origin, final String source,
                                 final Set<String> visited) {
        final String value = origin.isEmpty() ? source : origin;
        if (value.isEmpty() || "giga".equals(value)) {
            return "";
        }
        Entry owned = null;
        if (isLocalUrl(value)) {
            owned = entries.get(value.substring(LOCAL_PREFIX.length()));
        } else if (value.startsWith("file:")) {
            try {
                final File local = new File(java.net.URI.create(value))
                        .toPath().normalize().toFile();
                for (final Entry entry : entries.values()) {
                    if (file(entry).equals(local)) {
                        owned = entry;
                        break;
                    }
                }
            } catch (final IllegalArgumentException ignored) {
                // Unknown local forms retain their complete identity below.
            }
        }
        if (owned != null && owned.serviceId == serviceId && visited.add(owned.id)) {
            return saveIdentity(serviceId, owned.origin, owned.source, visited);
        }
        // SoundCloud and custom Bandcamp factory paths may resolve over the network. Only use
        // audited local parsers here; other services retain the caller's full canonical origin.
        if (serviceId != ServiceList.YouTube.getServiceId()
                && serviceId != ServiceList.PeerTube.getServiceId()
                && serviceId != ServiceList.MediaCCC.getServiceId()) {
            return "literal:" + value;
        }
        try {
            // Provider canonical URLs preserve instance hosts, unlike a bare federated stream id.
            return "origin:" + NewPipe.getService(serviceId).getStreamLHFactory()
                    .fromUrl(value).getUrl();
        } catch (final ExtractionException | IllegalArgumentException
                       | UnsupportedOperationException ignored) {
            // Preserve meaningful queries on unrecognized origins; never strip queries globally.
            return "literal:" + value;
        }
    }

    private static String mediaKind(final String mime) {
        if (mime.startsWith("audio/")) {
            return "audio";
        }
        if (mime.startsWith("video/")) {
            return "video";
        }
        return mime;
    }

    synchronized void refresh() throws IOException {
        for (final Entry entry : new ArrayList<>(entries.values())) {
            refreshEntry(entry);
        }
    }

    // Queue transitions check each local ID. Refreshing every other save here would turn
    // a single skip or popup switch into a quadratic number of filesystem checks.
    private Entry refreshEntry(final Entry entry) throws IOException {
        if (entry.state == State.DOWNLOADING) {
            final long size = file(entry).length();
            if (size != entry.bytes) {
                final Entry updated = entry.changed(State.DOWNLOADING, size, 0);
                entries.put(entry.id, updated);
                return updated;
            }
        } else if (entry.state == State.READY) {
            final File media = file(entry);
            if (entry.bytes <= 0 || !media.isFile() || !media.canRead()
                    || media.length() != entry.bytes) {
                final Entry missing = entry.changed(State.FAILED, entry.bytes, 0);
                save(missing);
                return missing;
            }
        }
        return entry;
    }

    private void requireCapacity() throws StorageFullException {
        if (usedBytes() >= limit || directory.getUsableSpace() < 1048576L) {
            throw new StorageFullException();
        }
    }

    private Entry require(final String id) throws IOException {
        final Entry entry = entries.get(id);
        if (entry == null) {
            throw new IOException("Offline item removed");
        }
        return entry;
    }

    private File part(final String id) {
        return new File(directory, id + ".part");
    }

    private void save(final Entry entry) throws IOException {
        variableFiles.clear();
        final Properties properties = new Properties();
        properties.setProperty("id", entry.id);
        properties.setProperty("title", entry.title);
        properties.setProperty("origin", entry.origin);
        properties.setProperty("service", Integer.toString(entry.serviceId));
        properties.setProperty("source", entry.source);
        properties.setProperty("mime", entry.mime);
        properties.setProperty("state", entry.state.name());
        if (entry.storageFull) {
            properties.setProperty("storageFull", "true");
        }
        properties.setProperty("bytes", Long.toString(entry.bytes));
        properties.setProperty("expires", Long.toString(entry.expiresAt));
        final File pending = new File(directory, entry.id + ".new");
        try (FileOutputStream output = new FileOutputStream(pending)) {
            properties.store(output, "backtube saved media");
            output.getFD().sync();
        }
        if (!entries.containsKey(entry.id)) {
            final List<String> order = new ArrayList<>(entries.keySet());
            order.add(entry.id);
            // Publish metadata only after the new entry is in the durable order.
            // A missing metadata ID in the order is ignored during restoration.
            persistOrder(order);
        }
        if (!pending.renameTo(new File(directory, entry.id + ".properties"))) {
            throw new IOException("Cannot persist offline state");
        }
        entries.put(entry.id, entry);
    }

    private void restoreOrder() throws IOException {
        final Properties saved = new Properties();
        final File file = new File(directory, "shelf-order");
        if (file.isFile() && file.length() <= 1_000_000) {
            try (InputStream input = new FileInputStream(file)) {
                saved.load(input);
            } catch (final IOException | IllegalArgumentException ignored) {
                // A corrupt order never invalidates or removes complete media.
                saved.clear();
            }
        }
        final Map<String, Entry> ordered = new LinkedHashMap<>();
        if ("1".equals(saved.getProperty("version"))) {
            for (final String id : saved.getProperty("ids", "").split(",")) {
                if (entries.containsKey(id)) {
                    ordered.put(id, entries.get(id));
                } else if (unreadableIds.contains(id)) {
                    unreadablePositions.putIfAbsent(id,
                            ordered.size() + unreadablePositions.size());
                }
            }
        }
        for (final Entry entry : entries.values()) {
            ordered.putIfAbsent(entry.id, entry);
        }
        final List<String> order = new ArrayList<>(ordered.keySet());
        if (!"1".equals(saved.getProperty("version"))
                || !storedIds(order).equals(saved.getProperty("ids"))) {
            try {
                persistOrder(order);
            } catch (final IOException ignored) {
                // Order repair is best effort; complete saved files remain readable.
            }
        }
        applyOrder(order);
    }

    private void applyOrder(final List<String> order) {
        final Map<String, Entry> ordered = new LinkedHashMap<>();
        for (final String id : order) {
            ordered.put(id, entries.get(id));
        }
        entries.clear();
        entries.putAll(ordered);
    }

    private String storedIds(final List<String> visible) {
        if (unreadablePositions.isEmpty()) {
            return String.join(",", visible);
        }
        // Reserve existing positions so reopening a repaired file does not send it to the end.
        final List<String> stored = new ArrayList<>(visible);
        unreadablePositions.forEach((id, position) ->
                stored.add(Math.min(position, stored.size()), id));
        return String.join(",", stored);
    }

    private void persistOrder(final List<String> order) throws IOException {
        final Properties saved = new Properties();
        saved.setProperty("version", "1");
        saved.setProperty("ids", storedIds(order));
        final File pending = new File(directory, "shelf-order.new");
        try (FileOutputStream output = new FileOutputStream(pending)) {
            saved.store(output, "backtube shelf order");
            output.getFD().sync();
        }
        if (!pending.renameTo(new File(directory, "shelf-order"))) {
            throw new IOException("Cannot persist offline order");
        }
    }

    private static void removeFile(final File file) throws IOException {
        if (file.exists() && !file.delete()) {
            throw new IOException("Cannot remove offline file");
        }
    }
}
