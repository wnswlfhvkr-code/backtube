package us.shandian.giga.get;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.os.Handler;
import android.os.Message;
import android.util.Log;

import org.junit.Test;
import org.schabi.newpipe.offline.OfflineStore;
import org.schabi.newpipe.streams.io.SharpStream;
import org.schabi.newpipe.streams.io.StoredFileHelper;

import java.io.ByteArrayInputStream;
import java.net.HttpURLConnection;

import us.shandian.giga.service.DownloadManagerService;

/** Storage limits cannot be fixed by repeating an HTTP request. No real connections are used. */
public class OfflineQuotaWorkerTest {
    private final SharpStream stream = mock(SharpStream.class);
    private final StoredFileHelper storage = mock(StoredFileHelper.class);
    private final HttpURLConnection connection = mock(HttpURLConnection.class);

    @Test public void allocationFailureDoesNotProbeTheServerAgain() throws Exception {
        final Fixture mission = fixture();
        doThrow(new OfflineStore.StorageFullException()).when(stream).setLength(anyLong());
        try (var ignored = mockStatic(Log.class)) {
            new DownloadInitializer(mission).run();
        }
        assertStopped(mission, 2);
        verify(stream).close();
    }

    @Test public void rangeWriteFailureDoesNotStartAnotherRequest() throws Exception {
        final Fixture mission = fixture();
        try (var ignored = mockStatic(Log.class)) {
            new DownloadRunnable(mission, 0).run();
        }
        assertStopped(mission, 1);
        verify(stream).close();
    }

    @Test public void fallbackWriteFailureDoesNotRestartTransfer() throws Exception {
        final Fixture mission = fixture();
        try (var ignored = mockStatic(Log.class)) {
            new DownloadRunnableFallback(mission).run();
        }
        assertStopped(mission, 1);
        verify(stream).close();
    }

    private Fixture fixture() throws Exception {
        when(storage.getStream()).thenReturn(stream);
        when(storage.canWrite()).thenReturn(true);
        when(storage.getTag()).thenReturn("offline:generated");
        when(connection.getResponseCode()).thenReturn(206);
        when(connection.getHeaderField("Content-Range")).thenReturn("bytes 0-15/16");
        when(connection.getHeaderField("Content-Length")).thenReturn("16");
        when(connection.getInputStream()).thenAnswer(
                call -> new ByteArrayInputStream(new byte[16]));
        doThrow(new OfflineStore.StorageFullException()).when(stream)
                .write(any(byte[].class), anyInt(), anyInt());
        return new Fixture(storage);
    }

    private static void assertStopped(final Fixture mission, final int requests) {
        assertEquals(requests, mission.requests);
        assertEquals(DownloadMission.ERROR_INSUFFICIENT_STORAGE, mission.errCode);
        assertFalse(mission.running);
        assertFalse(mission.enqueued);
        assertEquals(0, mission.done);
        verify(mission.mHandler).obtainMessage(DownloadManagerService.MESSAGE_ERROR, mission);
    }

    private final class Fixture extends DownloadMission {
        private int requests;

        Fixture(final StoredFileHelper file) {
            super(new String[]{"https://example.invalid/generated"}, file, 'a', null);
            length = 16;
            running = true;
            mHandler = mock(Handler.class);
            when(mHandler.obtainMessage(anyInt(), same(this))).thenReturn(mock(Message.class));
        }

        @Override HttpURLConnection openConnection(final String url, final boolean head,
                                                   final long start, final long end) {
            requests++;
            return connection;
        }

        @Override Block acquireBlock() {
            return new Block();
        }

        @Override void releaseBlock(final int position, final int saved) {
            assertEquals(0, saved);
        }
    }
}
