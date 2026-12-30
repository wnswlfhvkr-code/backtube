package org.schabi.newpipe.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.callOnMain;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.runOnMain;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.waitFor;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;
import androidx.test.platform.app.InstrumentationRegistry;

import org.schabi.newpipe.MainActivity;
import org.schabi.newpipe.NewPipeDatabase;
import org.schabi.newpipe.R;
import org.schabi.newpipe.database.AppDatabase;
import org.schabi.newpipe.database.history.model.StreamHistoryEntity;
import org.schabi.newpipe.database.playlist.model.PlaylistEntity;
import org.schabi.newpipe.database.playlist.model.PlaylistStreamEntity;
import org.schabi.newpipe.database.stream.model.StreamEntity;
import org.schabi.newpipe.offline.OfflineLibrary;
import org.schabi.newpipe.offline.OfflineStore;
import org.schabi.newpipe.util.NavigationHelper;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Room rows created for this test's generated files only. */
final class SavedListFixture implements AutoCloseable {
    private final Context context;
    private final AppDatabase database;
    private final List<StreamEntity> created = new ArrayList<>();
    private final String playlistTitle = "Offline " + UUID.randomUUID();
    private long playlist = -1;
    private MainActivity activity;

    SavedListFixture(final Context context) {
        this.context = context;
        database = NewPipeDatabase.getInstance(context);
    }

    void open(final OfflineLibrary library, final List<OfflineStore.Entry> saves,
              final boolean history) throws Exception {
        final List<StreamEntity> rows = new ArrayList<>();
        for (final OfflineStore.Entry save : saves) {
            final StreamEntity stream = new StreamEntity(library.queue(save).getItem());
            stream.setTitle("Offline row " + (rows.size() + 1));
            stream.setThumbnailUrl("file:///previous-installation.jpg");
            rows.add(stream);
        }
        library.store().delete(saves.get(0).id);
        openRows(rows, history);
        if (!history) {
            assertTrue(callOnMain(() -> header().getText().toString().contains(
                    context.getString(R.string.offline_playlist_count, 2, 3))));
        }
    }

    void openRows(final List<StreamEntity> rows, final boolean history) throws Exception {
        if (!history) {
            playlist = database.playlistDAO().insert(new PlaylistEntity(playlistTitle, false,
                    PlaylistEntity.DEFAULT_THUMBNAIL_ID, -1));
            assertTrue(playlist > 0);
        }
        final OffsetDateTime timestamp = OffsetDateTime.now(ZoneOffset.UTC);
        for (final StreamEntity stream : rows) {
            final int position = created.size();
            assertTrue(database.streamDAO().getStream(stream.getServiceId(), stream.getUrl())
                    .blockingFirst().isEmpty());
            stream.setUid(database.streamDAO().insert(stream));
            assertTrue(stream.getUid() > 0);
            created.add(stream);
            if (history) {
                database.streamHistoryDAO().insert(new StreamHistoryEntity(stream.getUid(),
                        timestamp.minusSeconds(position), 1));
            } else {
                database.playlistStreamDAO().insert(new PlaylistStreamEntity(playlist,
                        stream.getUid(), position));
            }
        }
        activity = (MainActivity) InstrumentationRegistry.getInstrumentation().startActivitySync(
                new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        runOnMain(() -> {
            if (history) {
                NavigationHelper.openStatisticFragment(activity.getSupportFragmentManager());
            } else {
                NavigationHelper.openLocalPlaylistFragment(activity.getSupportFragmentManager(),
                        playlist, playlistTitle);
            }
        });
        assertTrue("generated rows did not load", waitFor(() -> callOnMain(() ->
                row(0) != null && row(1) != null && activity.hasWindowFocus()), 45));
    }

    TextView header() {
        return activity.findViewById(R.id.playlist_stream_count);
    }

    View row(final int position) {
        final View page = activity.findViewById(R.id.fragment_holder);
        final RecyclerView list = page.findViewById(R.id.items_list);
        if (list != null) {
            for (int index = 0; index < list.getChildCount(); index++) {
                final View child = list.getChildAt(index);
                final TextView title = child.findViewById(R.id.itemVideoTitleView);
                if (title != null && title.isShown()
                        && created.get(position).getTitle().contentEquals(title.getText())) {
                    return child;
                }
            }
        }
        return null;
    }

    void openMenu(final int position, final int label) throws Exception {
        assertTrue("row not ready", waitFor(() -> callOnMain(() ->
                activity.hasWindowFocus() && row(position) != null), 15));
        runOnMain(() -> {
            final View item = row(position);
            final TextView text = item.findViewById(playlist > 0
                    ? R.id.itemAdditionalDetails : R.id.itemUploaderView);
            assertEquals(context.getString(label), text.getText().toString());
            assertTrue(item.performLongClick());
        });
    }

    @Override
    public void close() throws Exception {
        if (activity != null) {
            runOnMain(activity::finish);
        }
        if (playlist > 0) {
            database.playlistDAO().deletePlaylist(playlist);
        }
        for (final StreamEntity stream : created) {
            database.streamDAO().delete(stream);
        }
    }
}
