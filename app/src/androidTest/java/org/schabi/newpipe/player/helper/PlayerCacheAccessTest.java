package org.schabi.newpipe.player.helper;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assume.assumeNotNull;

import android.content.Context;
import android.content.ContextWrapper;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.exoplayer2.upstream.ByteArrayDataSource;
import com.google.android.exoplayer2.upstream.DataSourceUtil;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.DefaultBandwidthMeter;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.schabi.newpipe.util.StateSaver;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

@RunWith(AndroidJUnit4.class)
public class PlayerCacheAccessTest {
    private final Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final Context offline = new ContextWrapper(target) {
        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public File getExternalCacheDir() {
            throw new AssertionError("Offline playback should not need shared storage");
        }
    };

    @Test
    public void initialStateDoesNotWaitForExternalStorage() {
        try {
            StateSaver.init(offline);
        } finally {
            StateSaver.init(target);
        }
    }

    @Test
    public void buildingPlayerAndItsFactoriesDoesNotOpenTheStreamingCache() {
        final PlayerDataSource sources = new PlayerDataSource(offline,
                new DefaultBandwidthMeter.Builder(target).build());
        assertNotNull(sources.getProgressiveMediaSourceFactory());
        assertNotNull(sources.getLiveHlsMediaSourceFactory());
        assertNotNull(sources.getYoutubeHlsMediaSourceFactory());
        assertNotNull(sources.getYoutubeDashMediaSourceFactory());
        assertNotNull(sources.getYoutubeProgressiveMediaSourceFactory());
    }

    @Test
    public void cachedStreamsStillShareOneCacheAndReadBackTheOriginalBytes() throws IOException {
        assumeNotNull(target.getExternalCacheDir());
        final DefaultBandwidthMeter meter = new DefaultBandwidthMeter.Builder(target).build();
        final byte[] contents = {1, 2, 3, 4};
        // Both factories use in-memory sources. No HTTP client is involved.
        final CacheDataSource first = (CacheDataSource) new CacheFactory(target, meter,
                () -> new ByteArrayDataSource(contents)).createDataSource();
        final CacheDataSource second = (CacheDataSource) new CacheFactory(target, meter,
                () -> new ByteArrayDataSource(new byte[]{5})).createDataSource();
        assertSame(first.getCache(), second.getCache());
        final String key = "https://cache-test.invalid/" + UUID.randomUUID();
        final DataSpec request = new DataSpec(Uri.parse(key));
        try {
            assertArrayEquals(contents, read(first, request));
            assertArrayEquals(contents, read(second, request));
        } finally {
            first.getCache().removeResource(key);
        }
    }

    private static byte[] read(final CacheDataSource source, final DataSpec request)
            throws IOException {
        try {
            source.open(request);
            return DataSourceUtil.readToEnd(source);
        } finally {
            source.close();
        }
    }
}
