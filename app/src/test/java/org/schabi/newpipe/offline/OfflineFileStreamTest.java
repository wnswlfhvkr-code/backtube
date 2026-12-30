package org.schabi.newpipe.offline;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.File;
import java.io.ByteArrayInputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class OfflineFileStreamTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void repeatedSmallWritesDoNotScanEverySavedFile() throws Exception {
        final var root = new File(temporary.newFolder().getPath()) {
            private int scans;

            @Override public File[] listFiles() {
                scans++;
                return super.listFiles();
            }
        };
        final OfflineStore store = new OfflineStore(root, 600);
        final OfflineStore.Entry first = store.beginDownload("One", "", 0, "audio/wav");
        final OfflineStore.Entry second = store.beginDownload("Two", "", 0, "audio/wav");
        try (OfflineFileStream one = new OfflineFileStream(store.file(first), store, first.id);
             OfflineFileStream two = new OfflineFileStream(store.file(second), store, second.id)) {
            root.scans = 0;
            one.setLength(300);
            for (int i = 0; i < 300; i++) {
                one.write((byte) i);
                two.write((byte) i);
            }
            assertTrue("directory enumerated " + root.scans + " times", root.scans <= 2);
            assertThrows(OfflineStore.StorageFullException.class, () -> one.write((byte) 3));
            assertEquals(600, store.usedBytes());
        }
    }

    @Test public void retainedDeletionAndLimitChangesAdjustTheNextWrite() throws Exception {
        final OfflineStore store = new OfflineStore(temporary.newFolder(), 100);
        final var existing = store.create("Saved", "", 0, "content://test/item", "audio/wav");
        store.copy(existing.id, new ByteArrayInputStream(new byte[40]));
        final var pending = store.beginDownload("One", "", 0, "audio/wav");
        try (var out = new OfflineFileStream(store.file(pending), store, pending.id)) {
            out.setLength(60);
            out.write((byte) 1);
            store.setLimitBytes(99);
            assertThrows(OfflineStore.StorageFullException.class, () -> out.write((byte) 2));
            store.setLimitBytes(100);
            out.write((byte) 3);
            store.retain(existing.id);
            store.delete(existing.id);
            assertThrows(OfflineStore.StorageFullException.class, () -> out.setLength(61));
            store.release(existing.id);
            out.setLength(100);
            assertThrows(OfflineStore.StorageFullException.class, () -> out.setLength(101));
            assertEquals(100, store.usedBytes());
        }
    }

    @Test public void copyingLocalFileSharesTheBudgetWithGrowingDownload() throws Exception {
        final OfflineStore store = new OfflineStore(temporary.newFolder(), 100);
        final var pending = store.beginDownload("One", "", 0, "audio/wav");
        final var imported = store.create("Saved", "", 0, "content://test/item", "audio/wav");
        try (var out = new OfflineFileStream(store.file(pending), store, pending.id)) {
            out.write(new byte[20]);
            store.copy(imported.id, new ByteArrayInputStream(new byte[50]) {
                @Override public synchronized int read(final byte[] b, final int offset,
                                                       final int length) {
                    final int count = super.read(b, offset, length);
                    if (count < 0) {
                        assertThrows(OfflineStore.StorageFullException.class,
                                () -> out.setLength(51));
                        try {
                            out.setLength(50);
                        } catch (final IOException error) {
                            throw new AssertionError(error);
                        }
                    }
                    return count;
                }
            });
            assertEquals(100, store.usedBytes());
            assertThrows(OfflineStore.StorageFullException.class, () -> out.setLength(51));
        }
    }

    @Test public void randomAccessOutputCannotGrowPastSharedQuota() throws Exception {
        final OfflineStore store = new OfflineStore(temporary.newFolder(), 100);
        final OfflineStore.Entry first = store.beginDownload("One", "", 0, "audio/wav");
        final OfflineStore.Entry second = store.beginDownload("Two", "", 0, "audio/wav");
        try (OfflineFileStream one = new OfflineFileStream(store.file(first), store, first.id);
             OfflineFileStream two = new OfflineFileStream(store.file(second), store, second.id)) {
            one.write(new byte[60]);
            assertThrows(IOException.class, () -> two.setLength(41));
            two.write(new byte[40]);
            one.seek(59);
            one.write((byte) 1);
            assertThrows(IOException.class, () -> one.write((byte) 2));
            assertEquals(100, store.usedBytes());
        }
    }

    @Test public void deletedIdentityCannotWriteThroughStillOpenHandle() throws Exception {
        final OfflineStore store = new OfflineStore(temporary.newFolder(), 100);
        final OfflineStore.Entry entry = store.beginDownload("One", "", 0, "audio/wav");
        // Windows cannot unlink an open RandomAccessFile. Keep a live backing handle here;
        // OfflineFileStreamDeviceTest verifies Android unlink of the actual store file.
        final File backing = temporary.newFile("live-output");
        try (OfflineFileStream output = new OfflineFileStream(backing, store, entry.id)) {
            output.write(new byte[20]);
            store.delete(entry.id);
            assertThrows(IOException.class, () -> output.write(new byte[10]));
            assertThrows(IOException.class, () -> output.setLength(30));
            assertEquals(20, backing.length());
        }
        assertEquals(0, store.usedBytes());
    }

    @Test public void completedOrDeletedDownloadCannotBeReopenedForWriting() throws Exception {
        final OfflineStore store = new OfflineStore(temporary.newFolder(), 100);
        final var entry = store.beginDownload("One", "", 0, "audio/wav");
        final File file = store.file(entry);
        try (var output = OfflineFileStream.open(file, store, entry.id)) {
            output.write(new byte[30]);
            store.finishDownload(entry.id, file);
            assertThrows(IOException.class, () -> output.setLength(1));
        }
        assertThrows(IOException.class, () -> OfflineFileStream.open(file, store, entry.id));
        assertThrows(IOException.class, () -> store.discardIncompleteFile(entry.id, file));
        assertEquals(30, file.length());
        store.deleteDownload(entry.id, file);
        assertFalse(file.exists());
        assertThrows(IOException.class, () -> OfflineFileStream.open(file, store, entry.id));
        assertThrows(IOException.class, () -> store.restoreDownloadFile(entry.id, file));
        assertFalse(file.exists());
    }

    @Test public void pathAndRecordMustIdentifyTheSameOwnedDownload() throws Exception {
        final OfflineStore store = new OfflineStore(temporary.newFolder(), 100);
        final var entry = store.beginDownload("One", "", 0, "audio/wav");
        final var other = store.beginDownload("Two", "", 0, "audio/wav");
        final File file = store.file(other);
        try (var out = OfflineFileStream.open(store.file(entry), store, entry.id)) {
            out.write(new byte[7]);
        }
        assertThrows(IOException.class, () -> OfflineFileStream.open(file, store, entry.id));
        assertThrows(IOException.class, () -> store.restoreDownloadFile(entry.id, file));
        assertThrows(IOException.class, () -> store.discardIncompleteFile(entry.id, file));
        assertThrows(IOException.class, () -> store.finishDownload(entry.id, file));
        assertThrows(IOException.class, () -> store.deleteDownload(entry.id, file));
        assertTrue(file.exists());
        assertEquals(7, store.file(entry).length());
        assertEquals(OfflineStore.State.DOWNLOADING, store.get(entry.id).state);
        final var local = store.create("Local", "", 0, "content://test/owned", "audio/wav");
        store.copy(local.id, new ByteArrayInputStream(new byte[20]));
        assertThrows(IOException.class, () -> store.deleteDownload(local.id, store.file(local)));
        assertEquals(20, store.file(local).length());
    }
}
