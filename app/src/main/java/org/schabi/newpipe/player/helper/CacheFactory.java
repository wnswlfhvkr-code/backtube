package org.schabi.newpipe.player.helper;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.database.StandaloneDatabaseProvider;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DefaultDataSource;
import com.google.android.exoplayer2.upstream.FileDataSource;
import com.google.android.exoplayer2.upstream.TransferListener;
import com.google.android.exoplayer2.upstream.cache.CacheDataSink;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;
import com.google.android.exoplayer2.upstream.cache.LeastRecentlyUsedCacheEvictor;
import com.google.android.exoplayer2.upstream.cache.SimpleCache;

import java.io.File;

final class CacheFactory implements DataSource.Factory {
    private static final int CACHE_FLAGS = CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR;
    @Nullable private static SimpleCache sharedCache;

    private final Context context;
    private final TransferListener transferListener;
    private final DataSource.Factory upstreamDataSourceFactory;

    CacheFactory(final Context context,
                 final TransferListener transferListener,
                 final DataSource.Factory upstreamDataSourceFactory) {
        this.context = context.getApplicationContext();
        this.transferListener = transferListener;
        this.upstreamDataSourceFactory = upstreamDataSourceFactory;
    }

    // Offline playback never opens a cached stream. Wait until one is requested and share
    // the single directory lock across all formats, including concurrent audio/video loads.
    @Nullable
    private static synchronized SimpleCache getCache(final Context context) {
        if (sharedCache == null) {
            final File external = context.getExternalCacheDir();
            if (external == null) {
                return null;
            }
            final File directory = new File(external, "exoplayer");
            if (!directory.isDirectory() && !directory.mkdirs()) {
                return null;
            }
            sharedCache = new SimpleCache(directory,
                    new LeastRecentlyUsedCacheEvictor(PlayerHelper.getPreferredCacheSize()),
                    new StandaloneDatabaseProvider(context));
        }
        return sharedCache;
    }

    @NonNull
    @Override
    public DataSource createDataSource() {
        final DefaultDataSource dataSource = new DefaultDataSource.Factory(context,
                upstreamDataSourceFactory)
                .setTransferListener(transferListener)
                .createDataSource();

        final SimpleCache cache = getCache(context);
        if (cache == null) {
            return dataSource;
        }
        final FileDataSource fileSource = new FileDataSource();
        final CacheDataSink dataSink =
                new CacheDataSink(cache, PlayerHelper.getPreferredFileSize());
        return new CacheDataSource(cache, dataSource, fileSource, dataSink, CACHE_FLAGS, null);
    }
}
