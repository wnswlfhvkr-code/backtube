package org.schabi.newpipe.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.schabi.newpipe.streams.io.StoredFileHelper;

import java.io.File;
import java.io.IOException;

import us.shandian.giga.get.Mission;

/** Verifies Android unlink while the actual app-owned output stream remains open. */
@RunWith(AndroidJUnit4.class)
public class OfflineFileStreamDeviceTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    @Rule public TemporaryFolder temporary = new TemporaryFolder(
            context.getCacheDir());

    @Test public void deletedDownloadCannotWriteMoreBytes() throws Exception {
        final OfflineStore store = new OfflineStore(temporary.newFolder(), 100);
        final OfflineStore.Entry entry = store.beginDownload("One", "", 0, "audio/wav");
        final File file = store.file(entry);
        try (OfflineFileStream output = new OfflineFileStream(file, store, entry.id)) {
            output.write(new byte[20]);
            store.delete(entry.id);
            assertFalse("Android unlinks the actual open store file", file.exists());
            assertThrows(IOException.class, () -> output.write(new byte[10]));
            assertThrows(IOException.class, () -> output.setLength(30));
        }
        assertEquals(0, store.usedBytes());
    }

    @Test public void lateWorkerCannotRecreateDeletedOutput() throws Exception {
        assertTrue(context.getPackageName().contains(".debug."));
        final OfflineStore store = OfflineLibrary.get(context).store();
        final var entry = store.beginDownload("Late open", "", 0, "audio/wav");
        final File file = store.file(entry);
        final var storage = new StoredFileHelper(context, null, Uri.fromFile(file),
                "offline:" + entry.id);
        store.delete(entry.id);
        try {
            assertThrows(IOException.class, () -> storage.getStream().close());
            assertFalse(file.exists());
            assertFalse(storage.create());
            assertFalse(file.exists());
        } finally {
            java.nio.file.Files.deleteIfExists(file.toPath());
        }
    }

    @Test public void staleMissionCannotOpenOrEraseAnotherOutput() throws Exception {
        assertTrue(context.getPackageName().contains(".debug."));
        final OfflineStore store = OfflineLibrary.get(context).store();
        final var entry = store.beginDownload("Mismatch", "", 0, "audio/wav");
        try {
            final File unrelated = temporary.newFile("another-output");
            final var storage = new StoredFileHelper(context, null, Uri.fromFile(unrelated),
                    "offline:" + entry.id);
            assertThrows(IOException.class, () -> storage.getStream().close());
            assertFalse(storage.delete());
            assertTrue(unrelated.exists());
            assertTrue(store.file(entry).exists());
        } finally {
            store.delete(entry.id);
        }
    }

    @Test public void missionDeletionAfterCommitWaitsForLastPlayer() throws Exception {
        assertTrue(context.getPackageName().contains(".debug."));
        final OfflineStore store = OfflineLibrary.get(context).store();
        final var entry = store.beginDownload("In use", "", 0, "audio/wav");
        final File file = store.file(entry);
        try {
            final Mission mission = new Mission() { };
            mission.storage = new StoredFileHelper(context, null, Uri.fromFile(file),
                    "offline:" + entry.id);
            try (var stream = mission.storage.getStream()) {
                stream.write(new byte[20]);
            }
            mission.storage.commitOfflineDownload();
            store.retain(entry.id);
            try {
                assertTrue(mission.delete());
                assertEquals(20, file.length());
                assertNull(store.get(entry.id));
                assertThrows(IOException.class, () -> mission.storage.getStream().close());
            } finally {
                store.release(entry.id);
            }
            assertFalse(file.exists());
        } finally {
            store.delete(entry.id);
        }
    }

    @Test public void processingFailureCanOnlyDiscardAndRestoreIncompleteOutput() throws Exception {
        assertTrue(context.getPackageName().contains(".debug."));
        final OfflineStore store = OfflineLibrary.get(context).store();
        final var entry = store.beginDownload("Processing", "", 0, "audio/wav");
        final File file = store.file(entry);
        try {
            final var storage = new StoredFileHelper(context, null, Uri.fromFile(file),
                    "offline:" + entry.id);
            try (var out = storage.getStream()) {
                out.write(new byte[20]);
            }
            assertTrue(storage.discardIncompleteFile());
            assertFalse(file.exists());
            assertEquals(OfflineStore.State.DOWNLOADING, store.get(entry.id).state);
            assertThrows(IOException.class, () -> storage.getStream().close());
            assertTrue(storage.create());
            assertEquals(0, file.length());
            try (var out = storage.getStream()) {
                out.write(new byte[32]);
            }
            storage.commitOfflineDownload();
            assertFalse(storage.discardIncompleteFile());
            assertFalse(storage.create());
            assertThrows(IOException.class, storage::truncate);
            assertEquals(32, file.length());
            assertEquals(OfflineStore.State.READY, store.get(entry.id).state);
        } finally {
            store.delete(entry.id);
        }
    }

    @Test public void ordinaryDownloadsStillUseTheirOriginalFile() throws Exception {
        final File file = temporary.newFile("ordinary");
        final var storage = new StoredFileHelper(context, null, Uri.fromFile(file), "audio");
        try (var output = storage.getStream()) {
            output.write(new byte[11]);
        }
        assertEquals(11, file.length());
        assertTrue(storage.discardIncompleteFile());
        assertFalse(file.exists());
        assertTrue(storage.create());
        assertTrue(file.isFile());
        assertTrue(storage.delete());
        assertFalse(file.exists());
    }
}
