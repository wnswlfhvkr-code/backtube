package org.schabi.newpipe.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.schabi.newpipe.player.SavedPlaybackTestSupport.callOnMain;

import android.content.Context;
import android.graphics.Rect;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.NewPipeDatabase;
import org.schabi.newpipe.R;
import org.schabi.newpipe.database.stream.model.StreamEntity;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.offline.OfflineLibrary;
import org.schabi.newpipe.player.SavedPlaybackTestSupport.RejectNetwork;
import org.schabi.newpipe.util.Localization;

import java.io.FileInputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

/** A 10:35 online row and a generated 4:47 file in an older playlist sum to 15:22. */
@RunWith(AndroidJUnit4.class)
public class SavedPlaylistDurationDeviceTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test
    public void mixedPlaylistReadsMissingDurationWithoutChangingExistingRows() throws Exception {
        assertTrue(context.getPackageName().contains(".debug."));
        final var store = OfflineLibrary.get(context).store();
        final var wav = SavedPlaybackTestSupport.createSilentWav(context, 287);
        try (RejectNetwork network = new RejectNetwork()) {
            final var save = store.create("Generated WAV", "", 0, wav.toURI().toString(),
                    "audio/wav");
            try {
                store.copy(save.id, new FileInputStream(wav));
                checkOrder(save.localUrl(), false);
                checkOrder(save.localUrl(), true);
                assertEquals(0, network.requests.get());
            } finally {
                store.delete(save.id);
            }
        } finally {
            Files.deleteIfExists(wav.toPath());
        }
    }

    private void checkOrder(final String localUrl, final boolean savedFirst) throws Exception {
        final String url = "https://example.invalid/watch?v=" + UUID.randomUUID();
        final var video = new StreamInfoItem(0, url, "Video metadata", StreamType.VIDEO_STREAM);
        video.setUploaderName("Generated");
        video.setDuration(635);
        final var audio = new StreamInfoItem(0, localUrl, "Saved audio", StreamType.AUDIO_STREAM);
        audio.setUploaderName(context.getString(R.string.offline_audio_copy));
        audio.setDuration(-1);
        final StreamEntity online = new StreamEntity(video);
        final StreamEntity local = new StreamEntity(audio);
        try (SavedListFixture list = new SavedListFixture(context)) {
            list.openRows(savedFirst ? List.of(local, online) : List.of(online, local), false);
            callOnMain(() -> {
                final TextView header = list.header();
                assertTrue(header.getGlobalVisibleRect(new Rect()));
                assertEquals(Localization.concatenateStrings(
                        context.getString(R.string.offline_playlist_count, 2, 2),
                        Localization.getDurationString(922, true, true)),
                        header.getText().toString());
                for (int i = 0; i < header.getLineCount(); i++) {
                    assertEquals(0, header.getLayout().getEllipsisCount(i));
                }
                final TextView time = list.row(savedFirst ? 0 : 1).findViewById(
                        R.id.itemDurationView);
                assertTrue(time.getGlobalVisibleRect(new Rect()));
                assertEquals(Localization.getDurationString(287), time.getText().toString());
                return true;
            });
            final var persisted = NewPipeDatabase.getInstance(context).streamDAO()
                    .getStream(0, localUrl).blockingFirst();
            assertEquals(1, persisted.size());
            assertEquals(-1, persisted.get(0).getDuration());
            if (Boolean.parseBoolean(InstrumentationRegistry.getArguments()
                    .getString("captureOfflinePlayback"))) {
                PlaybackTestUi.captureScreen(context, savedFirst
                        ? "offline-duration-first.png" : "offline-duration-second.png");
            }
        }
    }
}
