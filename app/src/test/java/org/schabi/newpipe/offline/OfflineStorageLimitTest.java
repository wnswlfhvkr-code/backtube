package org.schabi.newpipe.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.SharedPreferences;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;

public class OfflineStorageLimitTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private final Context context = mock(Context.class);
    private SharedPreferences preferences;
    private Field singleton;
    private Object previous;

    @Before public void setUp() throws Exception {
        singleton = OfflineLibrary.class.getDeclaredField("instance");
        singleton.setAccessible(true);
        previous = singleton.get(null);
        singleton.set(null, null);
        when(context.getApplicationContext()).thenReturn(context);
        preferences = OfflineTestStorage.attachTo(context, temporary.getRoot());
    }

    @After public void restore() throws Exception {
        singleton.set(null, previous);
    }

    @Test public void unreadableLimitDoesNotPreventOpeningSavedMedia() throws Exception {
        final OfflineStore store = OfflineLibrary.get(context).store();
        final var entry = store.create("Generated", "", 0, "file:///test.wav", "audio/wav");
        store.copy(entry.id, new ByteArrayInputStream(new byte[9]));
        singleton.set(null, null);
        when(preferences.getInt("limit_mb", 0)).thenThrow(new ClassCastException("not an int"));
        final OfflineLibrary reopened = OfflineLibrary.get(context);
        assertEquals(500, reopened.storageLimitMb());
        assertEquals(OfflineStore.State.READY, reopened.store().get(entry.id).state);
        assertEquals(9, reopened.store().file(entry).length());
        verify(preferences, never()).edit();
    }

    @Test public void outOfRangeValuesCannotWrapOrClearTheStoredLimit() throws Exception {
        when(preferences.getInt("limit_mb", 0)).thenReturn(Integer.MAX_VALUE);
        final OfflineLibrary library = OfflineLibrary.get(context);
        assertEquals(2_147_483_647_000_000L, library.store().limitBytes());
        assertThrows(IllegalArgumentException.class, () -> library.setStorageLimitMb(0));
        assertThrows(IllegalArgumentException.class, () -> library.setStorageLimitMb(-1));
        assertEquals(Integer.MAX_VALUE, library.storageLimitMb());
        verify(preferences, never()).edit();
    }

    @Test public void unknownLengthImportKeepsStorageReasonUntilRetryAcrossRestart()
            throws Exception {
        final OfflineStore store = OfflineLibrary.get(context).store();
        store.setLimitBytes(8);
        final String id = store.create("Generated", "", 0, "content://test/import",
                "audio/wav").id;
        assertThrows(OfflineStore.StorageFullException.class,
                () -> store.copy(id, new ByteArrayInputStream(new byte[9])));
        store.fail(id);
        assertEquals(0, store.usedBytes());
        singleton.set(null, null);
        final OfflineLibrary reopened = OfflineLibrary.get(context);
        assertTrue(reopened.isCapacityFailure(id));
        assertTrue(reopened.store().prepareRetry(id));
        assertFalse(reopened.isCapacityFailure(id));
        reopened.store().copy(id, new ByteArrayInputStream(new byte[9]));
        singleton.set(null, null);
        assertFalse(OfflineLibrary.get(context).isCapacityFailure(id));
        assertEquals(OfflineStore.State.READY, OfflineLibrary.get(context).store().get(id).state);
    }
}
