package org.schabi.newpipe.offline;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/** Give the test app a private files directory and its own offline storage preferences. */
public final class OfflineTestStorage {
    private OfflineTestStorage() {
    }

    public static SharedPreferences attachTo(final Context context, final File directory) {
        final SharedPreferences preferences = mock(SharedPreferences.class);
        when(context.getFilesDir()).thenReturn(directory);
        when(context.getSharedPreferences("offline_storage", Context.MODE_PRIVATE))
                .thenReturn(preferences);
        return preferences;
    }
}
