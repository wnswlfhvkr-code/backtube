package org.schabi.newpipe.info_list.dialog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;

import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.offline.OfflineLibrary;
import org.schabi.newpipe.offline.OfflineStore;
import org.schabi.newpipe.offline.OfflineTestStorage;
import org.schabi.newpipe.player.helper.PlayerHolder;
import org.schabi.newpipe.util.external_communication.KoreUtils;
import org.schabi.newpipe.util.external_communication.ShareUtils;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.util.List;

/** Checks the entries actually assembled for a stream's long-press dialog. */
public class OnlineVideoLongPressMenuTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @After
    public void clearLibrary() throws Exception {
        final Field instance = OfflineLibrary.class.getDeclaredField("instance");
        instance.setAccessible(true);
        instance.set(null, null);
    }

    @Test
    public void onlineVideoKeepsOtherActionsAndOffersOneOfflineSave() throws Exception {
        final List<Integer> entries = entries(StreamType.VIDEO_STREAM,
                "https://example.invalid/watch?v=selected");

        assertEquals(1, count(entries, R.string.offline_save));
        assertFalse(entries.contains(R.string.start_here_on_background));
        assertFalse(entries.contains(R.string.start_here_on_popup));
        assertFalse(entries.contains(R.string.open_in_browser));
        assertTrue(entries.contains(R.string.download));
        assertTrue(entries.contains(R.string.add_to_playlist));
        assertTrue(entries.contains(R.string.share));
        assertTrue(entries.contains(R.string.show_channel_details));
    }

    @Test
    public void onlineAudioKeepsItsExistingMenu() throws Exception {
        final List<Integer> audio = entries(StreamType.AUDIO_STREAM,
                "https://example.invalid/audio");
        assertTrue(audio.contains(R.string.start_here_on_background));
        assertTrue(audio.contains(R.string.open_in_browser));
        assertFalse(audio.contains(R.string.offline_save));

        assertFalse(audio.contains(R.string.start_here_on_popup));
        assertTrue(audio.contains(R.string.share));
    }

    @Test
    public void savedAudioAndVideoHavePopupAndOnlyUsableActions() throws Exception {
        final OfflineStore store = store();
        for (final StreamType type : List.of(StreamType.AUDIO_STREAM, StreamType.VIDEO_STREAM)) {
            final String url = save(store, type, "").localUrl();
            final List<Integer> local = entries(type, url);
            assertTrue(local.contains(R.string.start_here_on_background));
            assertEquals(1, count(local, R.string.start_here_on_popup));
            assertTrue(local.contains(R.string.add_to_playlist));
            assertTrue(local.contains(R.string.offline_open_list));
            assertFalse(local.contains(R.string.open_in_browser));
            assertFalse(local.contains(R.string.share));
            assertFalse(local.contains(R.string.offline_save));
            assertFalse(local.contains(R.string.download));
            assertFalse(local.contains(R.string.show_channel_details));
            assertFalse(local.contains(R.string.play_with_kodi_title));
        }
    }

    @Test
    public void savedWebPageIsRecheckedAtClickAndNeverExposesLocalPreview() throws Exception {
        final OfflineStore store = store();
        final String origin = "https://example.invalid/watch?v=selected";
        final StreamType video = StreamType.VIDEO_STREAM;
        final OfflineStore.Entry saved = save(store, video, origin);
        final List<Integer> local = entries(video, saved.localUrl());
        assertTrue(local.contains(R.string.open_in_browser));
        assertTrue(local.contains(R.string.share));

        final Context context = mock(Context.class);
        final Fragment fragment = mock(Fragment.class);
        when(fragment.requireContext()).thenReturn(context);
        final StreamInfoItem item = new StreamInfoItem(1, saved.localUrl(), "Selected", video);
        try (MockedStatic<ShareUtils> shares = mockStatic(ShareUtils.class)) {
            StreamDialogDefaultEntry.SHARE.action.onClick(fragment, item);
            StreamDialogDefaultEntry.OPEN_IN_BROWSER.action.onClick(fragment, item);
            shares.verify(() -> ShareUtils.shareText(context, "Selected", origin));
            shares.verify(() -> ShareUtils.openUrlInBrowser(context, origin));
            shares.verifyNoMoreInteractions();
            shares.clearInvocations();
            store.delete(saved.id);
            StreamDialogDefaultEntry.SHARE.action.onClick(fragment, item);
            StreamDialogDefaultEntry.OPEN_IN_BROWSER.action.onClick(fragment, item);
            shares.verifyNoInteractions();
        }
    }

    @Test
    public void removedFileKeepsAPathBackToTheShelfWithoutBrokenActions() throws Exception {
        store();
        final List<Integer> local = entries(StreamType.VIDEO_STREAM, "backtube-offline:gone");
        assertFalse(local.contains(R.string.start_here_on_background));
        assertFalse(local.contains(R.string.start_here_on_popup));
        assertFalse(local.contains(R.string.add_to_playlist));
        assertFalse(local.contains(R.string.open_in_browser));
        assertFalse(local.contains(R.string.share));
        assertTrue(local.contains(R.string.offline_open_list));
    }

    private OfflineStore store() throws Exception {
        clearLibrary();
        final Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        OfflineTestStorage.attachTo(context, temporary.getRoot());
        return OfflineLibrary.get(context).store();
    }

    private static OfflineStore.Entry save(final OfflineStore store, final StreamType type,
                                           final String origin) throws Exception {
        final OfflineStore.Entry entry = store.create("Saved", origin, 1, "content://test/" + type,
                type == StreamType.AUDIO_STREAM ? "audio/mpeg" : "video/mp4");
        store.copy(entry.id, new ByteArrayInputStream(new byte[]{1, 2, 3}));
        return entry;
    }

    private static int count(final List<Integer> entries, final int resource) {
        return (int) entries.stream().filter(value -> value == resource).count();
    }

    @SuppressWarnings("unchecked")
    private static List<Integer> entries(final StreamType type, final String url)
            throws Exception {
        final Activity activity = mock(Activity.class);
        final Context context = mock(Context.class);
        when(context.getResources()).thenReturn(mock(Resources.class));
        final SharedPreferences preferences = mock(SharedPreferences.class);
        final StreamInfoItem item = new StreamInfoItem(1, url, "Selected", type);
        final PlayerHolder holder = mock(PlayerHolder.class);
        try (MockedStatic<PlayerHolder> players = mockStatic(PlayerHolder.class);
             MockedStatic<PreferenceManager> preference = mockStatic(PreferenceManager.class);
             MockedStatic<KoreUtils> kodi = mockStatic(KoreUtils.class)) {
            players.when(PlayerHolder::getInstance).thenReturn(holder);
            preference.when(() -> PreferenceManager.getDefaultSharedPreferences(context))
                    .thenReturn(preferences);
            final InfoItemDialog.Builder builder = new InfoItemDialog.Builder(activity, context,
                    mock(Fragment.class), item, false)
                    .addDefaultBeginningEntries()
                    .addDefaultEndEntries();
            final Field field = InfoItemDialog.Builder.class.getDeclaredField("entries");
            field.setAccessible(true);
            return ((List<StreamDialogEntry>) field.get(builder)).stream()
                    .map(entry -> entry.resource).toList();
        }
    }
}
