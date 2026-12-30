package org.schabi.newpipe.offline;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;

public class OfflineStoreTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private File root;
    private OfflineStore store;
    private int nextRecording;

    @Before public void setup() throws IOException {
        root = temporary.newFolder();
        store = new OfflineStore(root, 100);
    }

    private OfflineStore.Entry create() throws IOException {
        return store.create("My recording", "https://example.invalid/owned/" + nextRecording++, 0,
                "content://test/recording", "audio/wav");
    }

    @Test public void raisedLimitAllowsMoreOfflineDataImmediately() throws Exception {
        final OfflineStore.Entry existing = create();
        store.copy(existing.id, new ByteArrayInputStream(new byte[90]));
        assertThrows(OfflineStore.StorageFullException.class,
                () -> store.beginDownload("Download", "", 0, "audio/wav", 20));

        store.setLimitBytes(120);
        assertEquals(120, store.limitBytes());
        store.checkImportSize(30);
        assertThrows(OfflineStore.StorageFullException.class, () -> store.checkImportSize(31));

        final OfflineStore.Entry download =
                store.beginDownload("Download", "", 0, "audio/wav", 20);
        store.checkGrowth(download.id, 30);
        assertThrows(OfflineStore.StorageFullException.class,
                () -> store.checkGrowth(download.id, 31));
    }

    @Test public void loweringLimitKeepsSavedDataAndBlocksNewWrites() throws Exception {
        final OfflineStore.Entry existing = create();
        store.copy(existing.id, new ByteArrayInputStream(new byte[90]));
        final OfflineStore.Entry queued = create();

        store.setLimitBytes(80);

        assertEquals(OfflineStore.State.READY, store.get(existing.id).state);
        assertEquals(90, store.file(existing).length());
        assertThrows(OfflineStore.StorageFullException.class, this::create);
        assertThrows(OfflineStore.StorageFullException.class,
                () -> store.copy(queued.id, new ByteArrayInputStream(new byte[1])));
        assertEquals(90, store.usedBytes());
        assertEquals(store.file(existing), store.retain(existing.id));
    }

    @Test public void quotaReducedBetweenLastByteAndRegistrationIsRecoverable() throws Exception {
        final OfflineStore.Entry existing = create();
        store.copy(existing.id, new ByteArrayInputStream(new byte[40]));
        final OfflineStore.Entry download =
                store.beginDownload("Received", "", 0, "audio/wav", 60);
        assertTrue(store.claimDownload(download.id));
        try (var output = new java.io.FileOutputStream(store.file(download))) {
            store.checkGrowth(download.id, 60);
            output.write(new byte[60]);
        }
        store.setLimitBytes(99);
        assertThrows(OfflineStore.StorageFullException.class,
                () -> store.finishDownload(download.id));
        assertEquals(100, store.usedBytes());
        assertEquals(OfflineStore.State.DOWNLOADING, store.get(download.id).state);
        assertEquals(60, store.file(download).length());
        assertEquals(OfflineStore.State.READY, store.get(existing.id).state);
        assertFalse(store.claimDownload(download.id));

        final var restored = new OfflineStore(root, 99);
        assertThrows(OfflineStore.StorageFullException.class,
                () -> restored.finishDownload(download.id));
        restored.setLimitBytes(100);
        restored.finishDownload(download.id);
        restored.finishDownload(download.id);
        assertEquals(100, restored.usedBytes());
        assertEquals(2, restored.list().size());
        assertEquals(existing.id, restored.list().get(0).id);
        assertEquals(download.id, restored.list().get(1).id);
        assertEquals(OfflineStore.State.READY, restored.get(download.id).state);
    }

    @Test public void quotaReducedJustBeforeImportCommitKeepsOnlyTheExistingFile()
            throws Exception {
        final OfflineStore.Entry existing = create();
        store.copy(existing.id, new ByteArrayInputStream(new byte[50]));
        final OfflineStore.Entry importing = create();
        final ByteArrayInputStream source = new ByteArrayInputStream(new byte[49]) {
            @Override public synchronized int read(final byte[] buffer, final int offset,
                                                   final int count) {
                final int read = super.read(buffer, offset, count);
                if (read < 0) {
                    store.setLimitBytes(90);
                }
                return read;
            }
        };
        assertThrows(OfflineStore.StorageFullException.class,
                () -> store.copy(importing.id, source));
        assertEquals(OfflineStore.State.FAILED, store.get(importing.id).state);
        assertEquals(50, store.usedBytes());
        assertEquals(50, store.file(existing).length());
        assertFalse(store.file(importing).exists());
        store.setLimitBytes(99);
        assertTrue(store.prepareRetry(importing.id));
        store.copy(importing.id, new ByteArrayInputStream(new byte[49]));
        assertEquals(OfflineStore.State.READY, store.get(importing.id).state);
        assertEquals(2, store.list().size());
        assertEquals(99, store.usedBytes());
    }

    @Test public void manualOrderSurvivesReopenAndNewSavesAppend() throws Exception {
        final OfflineStore.Entry first = create();
        final OfflineStore.Entry second = create();
        final OfflineStore.Entry third = create();
        store.move(third.id, -2);
        assertEquals(third.id, store.list().get(0).id);
        store = new OfflineStore(root, 100);
        assertEquals(third.id, store.list().get(0).id);
        assertEquals(first.id, store.list().get(1).id);
        assertEquals(second.id, store.list().get(2).id);
        final OfflineStore.Entry added = create();
        store = new OfflineStore(root, 100);
        assertEquals(added.id, store.list().get(3).id);
    }

    @Test public void moveBoundsAndDeletionDoNotResurrectEntries() throws Exception {
        final OfflineStore.Entry first = create();
        final OfflineStore.Entry second = create();
        store.move(first.id, Integer.MIN_VALUE);
        store.move(second.id, Integer.MAX_VALUE);
        assertEquals(first.id, store.list().get(0).id);
        store.delete(first.id);
        store = new OfflineStore(root, 100);
        assertEquals(1, store.list().size());
        assertEquals(second.id, store.list().get(0).id);
        assertThrows(IOException.class, () -> store.move(first.id, -1));
    }

    @Test public void failedOrderWritePreservesVisibleOrderAndMedia() throws Exception {
        final OfflineStore.Entry first = create();
        final OfflineStore.Entry second = create();
        store.copy(first.id, new ByteArrayInputStream(new byte[20]));
        assertTrue(new File(root, "shelf-order.new").mkdir());
        assertThrows(IOException.class, () -> store.move(second.id, -1));
        assertEquals(first.id, store.list().get(0).id);
        assertEquals(20, store.file(first).length());
        assertTrue(new File(root, "shelf-order.new").delete());
        store = new OfflineStore(root, 100);
        assertEquals(first.id, store.list().get(0).id);
    }

    @Test public void missingRequiredMetadataDoesNotDeleteSavedBytes() throws Exception {
        for (final String missing : new String[]{"id", "state"}) {
            final File directory = temporary.newFolder();
            final OfflineStore isolated = new OfflineStore(directory, 100);
            final OfflineStore.Entry entry = isolated.create("Saved", "source:" + missing,
                    0, "content://test/recording", "audio/wav");
            isolated.copy(entry.id, new ByteArrayInputStream(new byte[]{1, 2, 3}));
            final File metadata = new File(directory, entry.id + ".properties");
            final Properties properties = new Properties();
            try (InputStream input = new FileInputStream(metadata)) {
                properties.load(input);
            }
            properties.remove(missing);
            try (FileOutputStream output = new FileOutputStream(metadata)) {
                properties.store(output, "test fixture");
            }
            final byte[] before = Files.readAllBytes(metadata.toPath());
            assertThrows(IOException.class, () -> new OfflineStore(directory, 100));
            assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(metadata.toPath())));
            assertTrue(java.util.Arrays.equals(new byte[]{1, 2, 3},
                    Files.readAllBytes(isolated.file(entry).toPath())));
        }
    }

    @Test public void failedFirstOrderWriteDoesNotPublishMetadataBeforeRetry() throws Exception {
        final File directory = temporary.newFolder();
        final OfflineStore isolated = new OfflineStore(directory, 100);
        final File blocker = new File(directory, "shelf-order.new");
        assertTrue(blocker.mkdir());
        assertThrows(IOException.class, () -> isolated.create("Saved", "source:one",
                0, "content://test/recording", "audio/wav"));
        final File[] published = directory.listFiles((parent, name) ->
                name.endsWith(".properties"));
        assertNotNull(published);
        assertEquals(0, published.length);
        assertTrue(blocker.delete());
        final OfflineStore reopened = new OfflineStore(directory, 100);
        assertTrue(reopened.list().isEmpty());
        final OfflineStore.Entry retry = reopened.create("Saved", "source:one",
                0, "content://test/recording", "audio/wav");
        assertEquals(retry.id, new OfflineStore(directory, 100).list().get(0).id);
        assertEquals(1, new OfflineStore(directory, 100).list().size());
    }

    @Test public void normalizedOrderIgnoresDuplicateAndUnknownIds() throws Exception {
        final OfflineStore.Entry first = create();
        final OfflineStore.Entry second = create();
        final Properties order = new Properties();
        order.setProperty("version", "1");
        order.setProperty("ids", second.id + "," + second.id + ",unknown");
        try (FileOutputStream output = new FileOutputStream(new File(root, "shelf-order"))) {
            order.store(output, "test order");
        }
        store = new OfflineStore(root, 100);
        assertEquals(2, store.list().size());
        assertEquals(second.id, store.list().get(0).id);
        assertEquals(first.id, store.list().get(1).id);
    }

    @Test public void legacyAndCorruptOrderRecoveryPreserveCompleteFiles() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[20]));
        assertTrue(new File(root, "shelf-order").delete());
        store = new OfflineStore(root, 100);
        assertEquals(entry.id, store.list().get(0).id);
        try (FileOutputStream output = new FileOutputStream(new File(root, "shelf-order"))) {
            output.write("version=broken\nids=unknown"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        store = new OfflineStore(root, 100);
        assertEquals(OfflineStore.State.READY, store.get(entry.id).state);
        assertEquals(20, store.file(entry).length());
    }

    @Test public void damagedMetadataDoesNotHideHealthySavesOrDeleteRecoverableBytes()
            throws Exception {
        final OfflineStore.Entry first = create();
        final OfflineStore.Entry broken = create();
        final OfflineStore.Entry last = create();
        for (final var entry : java.util.List.of(first, broken, last)) {
            store.copy(entry.id, new ByteArrayInputStream(new byte[15]));
        }
        final File metadata = new File(root, broken.id + ".properties");
        final byte[] backup = Files.readAllBytes(metadata.toPath());
        final File media = store.file(broken);
        final File unclaimed = new File(root, "unclaimed.media");
        Files.write(unclaimed.toPath(), new byte[]{1, 2});
        Files.writeString(metadata.toPath(), "id=" + broken.id + "\nstate=UNRECOGNIZED\n");
        final String damagedText = Files.readString(metadata.toPath());
        store = new OfflineStore(root, 100);
        assertTrue(store.hasUnreadableSaves());
        assertEquals(2, store.list().size());
        assertEquals(first.id, store.list().get(0).id);
        assertEquals(last.id, store.list().get(1).id);
        assertNull(store.find(0, broken.localUrl()));
        assertTrue(unclaimed.exists());
        assertEquals(47, store.usedBytes());
        store.move(last.id, -1);
        store = new OfflineStore(root, 100);
        assertEquals(last.id, store.list().get(0).id);
        assertEquals(damagedText, Files.readString(metadata.toPath()));
        assertEquals(15, media.length());
        Files.write(metadata.toPath(), backup);
        store = new OfflineStore(root, 100);
        assertFalse(store.hasUnreadableSaves());
        assertFalse(unclaimed.exists());
        assertEquals(3, store.list().size());
        assertEquals(last.id, store.list().get(0).id);
        assertEquals(broken.id, store.list().get(1).id);
        assertEquals(first.id, store.list().get(2).id);
        assertEquals(OfflineStore.State.READY, store.get(broken.id).state);
    }

    @Test public void mismatchedMetadataCannotClaimAnotherSavesIdentityOrOrphanItsFile()
            throws Exception {
        final OfflineStore.Entry mine = create();
        final OfflineStore.Entry unrelated = create();
        store.copy(mine.id, new ByteArrayInputStream(new byte[12]));
        store.copy(unrelated.id, new ByteArrayInputStream(new byte[16]));
        final File broken = new File(root, unrelated.id + ".properties");
        Files.writeString(broken.toPath(),
                "id=" + mine.id + "\nstate=READY\ntitle=Wrong title\nbytes=16\n");
        store = new OfflineStore(root, 100);
        assertEquals(1, store.list().size());
        assertEquals(mine.title, store.find(0, mine.localUrl()).title);
        assertEquals(16, store.file(unrelated).length());
        assertTrue(broken.exists());
    }

    @Test public void validOrderReopensWithoutRequiringAnOrderWrite() throws Exception {
        final OfflineStore.Entry first = create();
        final OfflineStore.Entry second = create();
        store.copy(first.id, new ByteArrayInputStream(new byte[20]));
        store.move(second.id, -1);
        final File pending = new File(root, "shelf-order.new");
        assertTrue(pending.mkdir());
        // Hide the write-fault fixture from orphan cleanup, while all actual I/O remains real.
        final File readOnlyOrderDirectory = new File(root.getPath()) {
            @Override public File[] listFiles() {
                return java.util.Arrays.stream(super.listFiles())
                        .filter(file -> !file.getName().equals("shelf-order.new"))
                        .toArray(File[]::new);
            }
        };
        store = new OfflineStore(readOnlyOrderDirectory, 100);
        assertEquals(second.id, store.list().get(0).id);
        assertEquals(OfflineStore.State.READY, store.get(first.id).state);
        assertEquals(20, store.retain(first.id).length());
        store.release(first.id);
        assertThrows(IOException.class, () -> store.move(first.id, -1));
        assertTrue(pending.delete());
    }

    @Test public void corruptOrderRepairWriteFailureStillAllowsExistingMedia() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[20]));
        try (FileOutputStream out = new FileOutputStream(new File(root, "shelf-order"))) {
            out.write("version=broken".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        final File pending = new File(root, "shelf-order.new");
        assertTrue(pending.mkdir());
        final File readOnlyOrderDirectory = new File(root.getPath()) {
            @Override public File[] listFiles() {
                return java.util.Arrays.stream(super.listFiles())
                        .filter(file -> !file.getName().equals("shelf-order.new"))
                        .toArray(File[]::new);
            }
        };
        store = new OfflineStore(readOnlyOrderDirectory, 100);
        assertEquals(entry.id, store.list().get(0).id);
        assertEquals(OfflineStore.State.READY, store.get(entry.id).state);
        assertTrue(pending.delete());
    }

    @Test public void completeCopySurvivesReopenAndPreservesOriginalIdentity() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[32]));
        store = new OfflineStore(root, 100);
        assertEquals(OfflineStore.State.READY, store.list().get(0).state);
        assertEquals(0, store.get(entry.id).expiresAt);
        assertEquals(32, store.usedBytes());
        assertEquals(entry.id, store.find(0, entry.origin).id);
        assertEquals(32, store.file(store.find(0, entry.origin)).length());
    }

    @Test public void internalIdentityCannotBeReplacedByAnEarlierOriginAlias() throws Exception {
        final OfflineStore.Entry target = create();
        store.copy(target.id, new ByteArrayInputStream(new byte[20]));
        final OfflineStore.Entry alias = store.create("Different recording",
                "https://example.invalid/alias",
                0, "content://test/other", "audio/wav");
        store.copy(alias.id, new ByteArrayInputStream(new byte[20]));
        // A generated legacy alias must remain distinguishable from the owned target identity.
        final File metadata = new File(root, alias.id + ".properties");
        final Properties properties = new Properties();
        try (InputStream input = new FileInputStream(metadata)) {
            properties.load(input);
        }
        properties.setProperty("origin", target.localUrl());
        try (FileOutputStream output = new FileOutputStream(metadata)) {
            properties.store(output, "generated legacy alias");
        }
        store = new OfflineStore(root, 100);
        store.move(alias.id, -1);
        assertEquals(target.id, store.find(0, target.localUrl()).id);
        assertEquals(target.id, store.find(-1, target.localUrl()).id);
        assertNull(store.find(0, "backtube-offline:unknown"));
    }

    @Test public void unknownLengthCannotExceedQuotaAndFailureIsNotPlayable() throws Exception {
        final OfflineStore.Entry entry = create();
        assertThrows(IOException.class,
                () -> store.copy(entry.id, new ByteArrayInputStream(new byte[101])));
        assertEquals(OfflineStore.State.FAILED, store.list().get(0).state);
        assertNull(store.find(0, entry.origin));
        assertEquals(0, store.usedBytes());
    }

    @Test public void sourceCloseFailureMustNeverExposeATemporaryReadyFile() throws Exception {
        final OfflineStore.Entry entry = create();
        final var input = new ByteArrayInputStream(new byte[9]) {
            private OfflineStore.State observed;

            @Override public void close() throws IOException {
                observed = store.get(entry.id).state;
                throw new IOException("Source provider rejected the transfer");
            }
        };
        assertThrows(IOException.class, () -> store.copy(entry.id, input));
        assertEquals(OfflineStore.State.IMPORTING, input.observed);
        assertEquals(OfflineStore.State.FAILED, store.get(entry.id).state);
        assertEquals(0, store.usedBytes());
        assertNull(store.find(0, entry.localUrl()));
    }

    @Test public void rejectedStaleCopyClosesInputWithoutChangingExistingMedia() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[11]));
        final var input = new ByteArrayInputStream(new byte[9]) {
            private int closes;

            @Override public void close() {
                closes++;
            }
        };
        assertThrows(IOException.class, () -> store.copy(entry.id, input));
        assertEquals(1, input.closes);
        assertEquals(OfflineStore.State.READY, store.get(entry.id).state);
        assertEquals(11, store.usedBytes());
    }

    @Test public void savedCopySurvivesMoreThanEightDaysAndReopen() throws Exception {
        final File original = temporary.newFile();
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[32]));
        writeLegacyMetadata(entry, OfflineStore.State.READY,
                System.currentTimeMillis() - 9L * 24 * 60 * 60 * 1000);
        assertNotNull(store.find(0, entry.origin));
        store = new OfflineStore(root, 100);
        assertEquals(OfflineStore.State.READY, store.get(entry.id).state);
        assertEquals(0, store.get(entry.id).expiresAt);
        assertTrue(store.file(entry).exists());
        assertTrue(original.exists());
    }

    @Test public void interruptedImportIsRecoverableButNeverComplete() throws Exception {
        final OfflineStore.Entry entry = create();
        store = new OfflineStore(root, 100);
        assertEquals(OfflineStore.State.INTERRUPTED, store.list().get(0).state);
        assertNull(store.find(0, entry.origin));
        store.prepareRetry(entry.id);
        store.copy(entry.id, new ByteArrayInputStream(new byte[20]));
        assertNotNull(store.find(0, entry.origin));
    }

    @Test public void deleteDuringImportCannotResurrectItem() throws Exception {
        final OfflineStore.Entry entry = create();
        final InputStream input = new ByteArrayInputStream(new byte[32]) {
            @Override public synchronized int read(final byte[] bytes, final int off,
                                                   final int length) {
                try {
                    store.delete(entry.id);
                } catch (final IOException error) {
                    throw new AssertionError(error);
                }
                return super.read(bytes, off, length);
            }
        };
        assertThrows(IOException.class, () -> store.copy(entry.id, input));
        assertTrue(store.list().isEmpty());
        assertFalse(store.file(entry).exists());
    }

    @Test public void missingOrTruncatedFileIsNotReady() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[32]));
        assertTrue(store.file(entry).delete());
        assertNull(store.find(0, entry.origin));
        assertEquals(OfflineStore.State.FAILED, store.list().get(0).state);
    }

    @Test public void emptyInputIsNotPlayable() throws Exception {
        final OfflineStore.Entry entry = create();
        assertThrows(IOException.class,
                () -> store.copy(entry.id, new ByteArrayInputStream(new byte[0])));
        assertNull(store.find(0, entry.origin));
    }

    @Test public void gigaPartialSurvivesRestartButIsNotPlayableUntilFinished() throws Exception {
        final OfflineStore.Entry entry = store.beginDownload("Owned audio", "owned:test", 0,
                "audio/wav");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(store.file(entry))) {
            out.write(new byte[20]);
        }
        store = new OfflineStore(root, 100);
        assertEquals(20, store.file(entry).length());
        assertNull(store.find(0, entry.origin));
        store.finishDownload(entry.id);
        assertNotNull(store.find(0, entry.origin));
        assertEquals(0, store.get(entry.id).expiresAt);
    }

    @Test public void gigaCannotFinalizeOverQuotaOrDeletedEntry() throws Exception {
        final OfflineStore.Entry entry = store.beginDownload("Owned audio", "owned:test", 0,
                "audio/wav");
        assertThrows(IOException.class, () -> store.checkGrowth(entry.id, 101));
        store.delete(entry.id);
        assertThrows(IOException.class, () -> store.finishDownload(entry.id));
    }

    @Test public void explicitDeleteWaitsForCurrentReaderBeforeReclaimingSpace() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[32]));
        store.retain(entry.id);
        store.delete(entry.id);
        assertNull(store.find(0, entry.origin));
        assertTrue(store.file(entry).exists());
        store.release(entry.id);
        assertFalse(store.file(entry).exists());
    }

    @Test public void legacyExpiredIntactFileIsRestoredInsteadOfDeleted() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[32]));
        writeLegacyMetadata(entry, OfflineStore.State.EXPIRED, 1);
        store = new OfflineStore(root, 100);
        assertEquals(OfflineStore.State.READY, store.get(entry.id).state);
        assertEquals(32, store.usedBytes());
        assertEquals(0, store.get(entry.id).expiresAt);
        assertNotNull(store.find(0, entry.localUrl()));
    }

    @Test public void legacyReadyDeadlineIsClearedDurablyBeforeCleanup() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[32]));
        writeLegacyMetadata(entry, OfflineStore.State.READY, 1);
        writeLegacyMetadata(entry, OfflineStore.State.READY,
                System.currentTimeMillis() - 9L * 24 * 60 * 60 * 1000);
        store = new OfflineStore(root, 100);
        assertNotNull(store.find(0, entry.origin));
        final Properties properties = new Properties();
        try (InputStream input = new FileInputStream(new File(root, entry.id + ".properties"))) {
            properties.load(input);
        }
        assertEquals("0", properties.getProperty("expires"));
        store = new OfflineStore(root, 100);
        assertEquals(32, store.retain(entry.id).length());
        store.release(entry.id);
        assertTrue(store.file(entry).exists());
    }

    @Test public void legacyExpiredMissingFileRemainsUnavailable() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[32]));
        writeLegacyMetadata(entry, OfflineStore.State.EXPIRED, 1);
        assertTrue(store.file(entry).delete());
        store = new OfflineStore(root, 100);
        assertEquals(OfflineStore.State.FAILED, store.get(entry.id).state);
        assertNull(store.find(0, entry.localUrl()));
        assertThrows(IOException.class, () -> store.retain(entry.id));
    }

    @Test public void legacyExpiredTruncatedFileIsNotPlayedOrSilentlyDeleted() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[32]));
        writeLegacyMetadata(entry, OfflineStore.State.EXPIRED, 1);
        try (FileOutputStream output = new FileOutputStream(store.file(entry))) {
            output.write(new byte[8]);
        }
        store = new OfflineStore(root, 100);
        assertEquals(OfflineStore.State.FAILED, store.get(entry.id).state);
        assertNull(store.find(0, entry.localUrl()));
        assertEquals(8, store.usedBytes());
        store.delete(entry.id);
        assertEquals(0, store.usedBytes());
    }

    @Test public void fullLibraryRejectsNewSavesWithoutEvictingExistingItems() throws Exception {
        final OfflineStore.Entry entry = create();
        store.copy(entry.id, new ByteArrayInputStream(new byte[100]));
        writeLegacyMetadata(entry, OfflineStore.State.READY,
                System.currentTimeMillis() - 9L * 24 * 60 * 60 * 1000);
        store = new OfflineStore(root, 100);
        assertThrows(OfflineStore.StorageFullException.class, this::create);
        assertThrows(OfflineStore.StorageFullException.class,
                () -> store.beginDownload("New", "", 0, "audio/wav"));
        assertEquals(1, store.list().size());
        assertEquals(100, store.usedBytes());
        assertNotNull(store.find(0, entry.origin));
    }

    @Test
    public void failedNewCopyPreservesSavedBytesAndReclaimsOnlyItsOwnPartial() throws Exception {
        final OfflineStore.Entry saved = create();
        store.copy(saved.id, new ByteArrayInputStream(new byte[80]));
        final OfflineStore.Entry extra = create();
        assertThrows(IOException.class,
                () -> store.copy(extra.id, new ByteArrayInputStream(new byte[21])));
        assertEquals(OfflineStore.State.READY, store.get(saved.id).state);
        assertEquals(OfflineStore.State.FAILED, store.get(extra.id).state);
        assertEquals(80, store.usedBytes());
        assertEquals(80, store.file(saved).length());
    }

    @Test public void preallocatedDownloadBytesStillCountAgainstCapacityAfterReopen()
            throws Exception {
        final OfflineStore.Entry saved = create();
        store.copy(saved.id, new ByteArrayInputStream(new byte[80]));
        final OfflineStore.Entry pending = store.beginDownload("Pending", "", 0, "audio/wav");
        try (java.io.RandomAccessFile output =
                     new java.io.RandomAccessFile(store.file(pending), "rw")) {
            output.setLength(20);
        }
        store = new OfflineStore(root, 100);
        assertEquals(100, store.usedBytes());
        assertEquals(OfflineStore.State.DOWNLOADING, store.get(pending.id).state);
        assertNull(store.find(0, pending.localUrl()));
        assertThrows(OfflineStore.StorageFullException.class, this::create);
        assertThrows(OfflineStore.StorageFullException.class,
                () -> store.checkGrowth(pending.id, 21));
        store.checkGrowth(pending.id, 20); // Overwriting reserved bytes needs no extra space.
        store.delete(pending.id);
        assertEquals(80, store.usedBytes());
        assertNotNull(store.find(0, saved.localUrl()));
    }

    @Test public void closingReaderDoesNotSilentlyRemoveDamagedSavedFile() throws Exception {
        final OfflineStore.Entry saved = create();
        store.copy(saved.id, new ByteArrayInputStream(new byte[32]));
        store.retain(saved.id);
        try (FileOutputStream output = new FileOutputStream(store.file(saved))) {
            output.write(new byte[8]);
        }
        assertEquals(OfflineStore.State.FAILED, store.get(saved.id).state);
        store.release(saved.id);
        assertEquals(8, store.usedBytes());
        assertTrue(store.file(saved).isFile());
    }

    private void writeLegacyMetadata(final OfflineStore.Entry entry, final OfflineStore.State state,
                                     final long expiry) throws IOException {
        final File metadata = new File(root, entry.id + ".properties");
        final Properties properties = new Properties();
        try (InputStream input = new FileInputStream(metadata)) {
            properties.load(input);
        }
        properties.setProperty("state", state.name());
        properties.setProperty("expires", Long.toString(expiry));
        try (FileOutputStream output = new FileOutputStream(metadata)) {
            properties.store(output, "Legacy retention fixture");
        }
    }

    @Test public void pauseWhileSourceOpensCannotBeUndoneByCopy() throws Exception {
        final OfflineStore.Entry entry = create();
        store.interrupt(entry.id);
        assertThrows(IOException.class,
                () -> store.copy(entry.id, new ByteArrayInputStream(new byte[32])));
        assertEquals(OfflineStore.State.INTERRUPTED, store.get(entry.id).state);
    }
}
