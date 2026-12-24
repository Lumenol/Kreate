@file:androidx.media3.common.util.UnstableApi

package app.kreate.di

import app.kreate.android.service.DownloadCacheState
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.kreate.android.Preferences
import app.kreate.android.service.DownloadHelper
import app.kreate.android.service.player.ErrorHandlingPolicy
import app.kreate.android.service.player.StatefulPlayer
import app.kreate.android.service.player.StatefulPlayerImpl
import app.kreate.android.service.player.VolumeObserver
import app.kreate.android.utils.isLocalFile
import it.fast4x.rimusic.enums.ExoPlayerCacheLocation
import me.knighthat.impl.DownloadHelperImpl
import me.knighthat.innertube.UserAgents
import okhttp3.OkHttpClient
import org.koin.core.module.dsl.singleOf
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.QualifierValue
import org.koin.dsl.bind
import org.koin.dsl.module
import kotlin.io.path.createTempDirectory


const val CHUNK_LENGTH = 512 * 1024L     // 512KB

private const val CACHE_DIRNAME = "exo_cache"
private const val DOWNLOAD_CACHE_DIRNAME = "exo_downloads"

private fun initCache(
    context: Context,
    size: Long,
    cacheDirName: String,
    allowEviction: Boolean
): Cache {
    val cacheEvictor = cacheEvictorFor( size, allowEviction )
    val cacheDir = when( size ) {
        // Temporary directory deletes itself after close
        // It means songs remain on device as long as it's open
        0L -> createTempDirectory( cacheDirName ).toFile()

        // Looks a bit ugly but what it does is
        // check location set by user and return
        // appropriate path with [cacheDirName] appended.
        else -> when( Preferences.EXO_CACHE_LOCATION.value ) {
            ExoPlayerCacheLocation.System   -> context.cacheDir
            ExoPlayerCacheLocation.Private  -> context.filesDir
            ExoPlayerCacheLocation.SPLIT    -> if( cacheDirName == DOWNLOAD_CACHE_DIRNAME ) context.filesDir else context.cacheDir
        }.resolve( cacheDirName )
    }
    // Ensure this location exists
    cacheDir.mkdirs()

    return SimpleCache( cacheDir, cacheEvictor, StandaloneDatabaseProvider(context) )
}

val playerModule = module {
    //<editor-fold desc="Cache">
    single( CacheType.CACHE ) {
        initCache( get(), Preferences.EXO_CACHE_SIZE.value, CACHE_DIRNAME, allowEviction = true )
    }
    single( CacheType.DOWNLOAD ) {
        initCache( get(), Preferences.EXO_DOWNLOAD_SIZE.value, DOWNLOAD_CACHE_DIRNAME, allowEviction = false )
    }
    factory( CacheType.CACHE ) {
        CacheDataSource.Factory()
                       .setCache( get(CacheType.CACHE) )
                       .setFlags( FLAG_IGNORE_CACHE_ON_ERROR )
    }
    factory( CacheType.DOWNLOAD ) {
        CacheDataSource.Factory()
                       .setCache( get(CacheType.DOWNLOAD) )
                       .setFlags( FLAG_IGNORE_CACHE_ON_ERROR )
    }
    //</editor-fold>

    single {
        ResolvingDataSource.Factory(
            DefaultDataSource.Factory(
                get(),
                OkHttpDataSource.Factory(get<OkHttpClient>())
                    // Don't use setUserAgent(): OkHttpDataSource appends it as an extra
                    // header, so it'd be sent alongside the User-Agent that innertubex
                    // puts in each stream's headers, and googlevideo rejects the mismatch.
                    // Default request properties are overridden by DataSpec's headers.
                    .setDefaultRequestProperties( mapOf( "User-Agent" to UserAgents.CHROME_WINDOWS ) )
            )
        ) { dataSpec ->
            if ( dataSpec.uri.isLocalFile() )
                // If this is a local file, no conversion needed
                // because its uri already points to a physical file
                dataSpec
            else
                resolveInnertubeMedia( dataSpec )
        }
    }

    // FIXME: This is technically usable but not recommended,
    //  new instance should be created on each injection.
    //  subscribers should use [PlaybackService]'s player instead of injecting
    //  an instance from Koin.
    // TODO: Convert this into factory
    single<StatefulPlayer> {
        //<editor-fold desc="DataSource">
        // Regular cache, then the network (or a local file)
        val streaming = get<CacheDataSource.Factory>(CacheType.CACHE)
            // The final upstream handles 2 cases, local files and remote files
            .setUpstreamDataSourceFactory( get<ResolvingDataSource.Factory>() )
            // Player is allowed to write chunks into this storage.
            .setCacheWriteDataSinkFactory(
                CacheDataSink.Factory()
                    .setCache( get(CacheType.CACHE) )
                    // Chunks are small so recovery can work better
                    .setFragmentSize( CHUNK_LENGTH )
                    // Bigger than default buffer size to avoid
                    // constant write to disk, but small enough
                    // to avoid data loss if app crashes
                    .setBufferSize( 64 * 1024 )     // 64KiB
            )
        // Download cache first, read-only, for downloads that are complete
        val downloaded = get<CacheDataSource.Factory>(CacheType.DOWNLOAD)
            .setCacheWriteDataSinkFactory( null )
            .setUpstreamDataSourceFactory( streaming )
        val downloadCache: Cache = get(CacheType.DOWNLOAD)
        val dataSource = DefaultMediaSourceFactory(
            CompletedDownloadsFirst( downloaded, streaming ) { songId ->
                val state = get<DownloadHelper>().downloads.value[songId]?.state
                DownloadCacheState.isDownloaded( state, downloadCache, songId )
            }
        )
        dataSource.setLoadErrorHandlingPolicy( ErrorHandlingPolicy() )
        //</editor-fold>
        //<editor-fold desc="Audio handlers">
        val handleAudioFocus by Preferences.AUDIO_SMART_PAUSE_DURING_CALLS
        val audioAttributes = AudioAttributes.Builder()
            .setUsage( C.USAGE_MEDIA )
            .setContentType( C.AUDIO_CONTENT_TYPE_MUSIC )
            .build()
        //</editor-fold>

        StatefulPlayerImpl(
            ExoPlayer.Builder( get() )
                .setMediaSourceFactory( dataSource )
                .setHandleAudioBecomingNoisy( true )
                .setWakeMode( C.WAKE_MODE_NETWORK )
                .setAudioAttributes( audioAttributes, handleAudioFocus )
                .setUsePlatformDiagnostics( false )
                // Up to 5 min of audio ahead instead of 50 s (about 6 MB at 160 kbps):
                // on a weak network, the end of a song and the start of the next one
                // are loaded well before they're needed, so playback doesn't cut
                .setLoadControl(
                    DefaultLoadControl.Builder()
                                      .setBufferDurationsMs( 120_000, 300_000, 1_000, 2_000 )
                                      .setPrioritizeTimeOverSizeThresholds( true )
                                      .build()
                )
                .build()
                .apply {
                    // Nothing renders this player's video, but the progressive
                    // fallback streams are muxed H.264 + AAC: without this a video
                    // decoder runs for nothing (from Craeckie/Kreate ad6df5e6)
                    trackSelectionParameters = trackSelectionParameters.buildUpon()
                                                                       .setTrackTypeDisabled( C.TRACK_TYPE_VIDEO, true )
                                                                       .build()
                }
        )
    }

    singleOf( ::VolumeObserver )
    singleOf( ::DownloadHelperImpl ) bind DownloadHelper::class
}

enum class CacheType : Qualifier {
    CACHE, DOWNLOAD;

    override val value: QualifierValue = toString().lowercase()
}