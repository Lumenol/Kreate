package app.kreate.android.service.innertube

import android.content.Context
import app.kreate.android.Preferences
import app.kreate.di.clearAllCachedStreamUrls
import co.touchlab.kermit.Logger
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeLogEvent
import com.metrolist.innertubex.InnerTubeLogLevel
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.PlaybackTrackingData
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.models.AccountInfo
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.response.AccountMenuResponse
import com.metrolist.music.utils.potoken.PoTokenGenerator
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import it.fast4x.rimusic.enums.AudioQualityFormat
import it.fast4x.rimusic.service.LoginRequiredException
import it.fast4x.rimusic.service.PlayableFormatNotFoundException
import it.fast4x.rimusic.service.UnplayableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import java.util.concurrent.ConcurrentHashMap
import com.metrolist.innertubex.extraction.PoTokenResult as InnerTubePoToken


/**
 * Kreate's gateway to `innertubex`. It owns the library's session
 * (cookie, visitor data, data sync id) and the stream extractor.
 */
object InnerTubeX: KoinComponent {

    private const val LOGGING_TAG = "InnerTubeX"
    private const val LIBRARY_BROWSE_ID = "FEmusic_library_landing"

    private val logger = Logger.withTag( LOGGING_TAG )

    private val libraryLogger = com.metrolist.innertubex.InnerTubeLogger { event: InnerTubeLogEvent ->
        // Library guarantees sensitive values are never put in the event
        val message = "${event.message} ${event.details}"
        when( event.level ) {
            InnerTubeLogLevel.DEBUG -> logger.d { message }
            InnerTubeLogLevel.INFO  -> logger.i { message }
            InnerTubeLogLevel.WARN  -> logger.w { message }
            InnerTubeLogLevel.ERROR -> logger.e { message }
        }
    }

    private val httpClient: HttpClient by lazy {
        HttpClient(OkHttp) {
            engine {
                preconfigured = get<OkHttpClient>().newBuilder()
                                                   .followRedirects( false )
                                                   .followSslRedirects( false )
                                                   .build()
            }
            install( HttpTimeout ) {
                requestTimeoutMillis = 60_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 15_000
            }
            install( ContentNegotiation ) {
                json( Json { ignoreUnknownKeys = true } )
            }
            install( ContentEncoding ) {
                gzip( 1f )
                deflate( 0.9f )
            }
            followRedirects = false
        }
    }

    val innerTube: InnerTube by lazy {
        InnerTube( httpClient, logger = libraryLogger ).also {
            it.applyAccount()
        }
    }

    /** The extractor and the cipher it uses, replaced together by [resetPlaybackSession] */
    private class Engine( val extractor: InnerTubeExtractor, val cipher: YouTubeCipherService )

    @Volatile
    private var engine: Engine? = null

    private val extractor: InnerTubeExtractor
        get() = (engine ?: synchronized( this ) { engine ?: createEngine().also { engine = it } }).extractor

    private fun createEngine(): Engine {
        val cipher = YouTubeCipherService( httpClient, logger = libraryLogger )
        val extractor = InnerTubeExtractor(
            configParser = YtConfigParserImpl(
                httpClient,
                innerTube,
                RemotePlayerConfigStore( httpClient, PlayerConfigRepository.disabled(), libraryLogger ),
                libraryLogger,
                cipher
            ),
            cipherService = cipher,
            innerTube = innerTube,
            tokenProvider = WebViewTokenProvider,
            logger = libraryLogger
        )
        return Engine( extractor, cipher )
    }

    //<editor-fold desc="Refused streams">
    /** Clients whose url was refused (403), per song: the next resolution skips them */
    private val refusedProfiles = ConcurrentHashMap<String, Set<String>>()

    // Whether the playback session was renewed for the current streak of refusals: once
    // per streak, never in a loop. A song that plays rearms it
    @Volatile
    private var renewedThisStreak = false

    /**
     * A stream url was refused (403): the song's next resolution skips [profileId].
     * @return `true` the first time in a streak: the caller renews the session
     * ([resetPlaybackSession]) and plays the same song again. Afterwards `false` until a
     * song plays; Settings → Data has the manual reset.
     */
    fun onStreamRefused( videoId: String, profileId: String? ): Boolean {
        if( profileId != null )
            refusedProfiles.merge( videoId, setOf( profileId ) ) { a, b -> a + b }
        if( renewedThisStreak ) return false
        renewedThisStreak = true
        logger.w { "stream of $videoId ($profileId) refused: renewing the playback session" }
        return true
    }

    /** A song plays: the next refusal starts a new streak */
    fun onStreamPlayed() {
        renewedThisStreak = false
    }

    /**
     * A fresh playback session, like an app restart: new anti-bot token, YouTube's player
     * code fetched again, refused clients and cached stream urls forgotten.
     * Automatic once per streak of refusals, or from Settings.
     */
    suspend fun resetPlaybackSession() {
        runCatching { WebViewTokenProvider.reset() }.onFailure { logger.e( it ) { "poToken reset failed" } }
        val old = synchronized( this ) { engine.also { engine = null } }
        runCatching { old?.cipher?.dispose() }.onFailure { logger.e( it ) { "player code reset failed" } }
        refusedProfiles.clear()
        clearAllCachedStreamUrls()
        logger.i { "playback session renewed" }
    }
    //</editor-fold>

    /**
     * Copy account's credentials from [Preferences] to the library's session.
     * Must be called whenever user logs in or out.
     */
    fun InnerTube.applyAccount() {
        cookie = Preferences.YOUTUBE_COOKIES.value.takeIf( String::isNotBlank )
        visitorData = Preferences.YOUTUBE_VISITOR_DATA.value.takeIf( String::isNotBlank )
        dataSyncId = Preferences.YOUTUBE_SYNC_ID.value.takeIf( String::isNotBlank )
    }

    /**
     * Resolve a playable audio stream of [videoId].
     *
     * HLS, SABR and bounded-range streams are excluded because the player
     * only fetches plain progressive urls.
     */
    @Throws(LoginRequiredException::class, UnplayableException::class, PlayableFormatNotFoundException::class)
    suspend fun extractStream( videoId: String, audioQuality: AudioQualityFormat ): ExtractedStream {
        val hints = ContentHints().withStreamCapabilities(
            allowHls = false,
            allowSabr = false,
            allowBoundedRange = false
        )
        val quality = when( audioQuality ) {
            AudioQualityFormat.Auto -> AudioQuality.AUTO
            AudioQualityFormat.High -> AudioQuality.HIGH
            AudioQualityFormat.Low  -> AudioQuality.LOW
        }

        try {
            val refused = refusedProfiles[videoId].orEmpty()
            return extractor.extract( videoId, hints, excludedClients = refused, audioQuality = quality )
                            ?: throw PlayableFormatNotFoundException()
        } catch( e: PlayableFormatNotFoundException ) {
            // Nothing left without the refused clients: they get another chance next time
            refusedProfiles.remove( videoId )
            throw e
        } catch( e: StreamResolveException ) {
            refusedProfiles.remove( videoId )
            throw when( e.reason ) {
                StreamResolveException.Reason.AGE_RESTRICTED    -> LoginRequiredException( e.message, e )
                StreamResolveException.Reason.NETWORK           -> e.cause ?: e
                else                                            -> UnplayableException( e.message, e )
            }
        }
    }

    /** Adds a playback to the account's YouTube history */
    suspend fun registerPlayback( tracking: PlaybackTrackingData ): Result<Unit> = runCatching {
        val url = requireNotNull( tracking.playbackUrl ) { "no playback url" }
        val response = innerTube.registerPlayback( YouTubeClient.WEB_REMIX, url, tracking.clientPlaybackNonce )
        // The library leaves refusals to the caller
        check( response.status.isSuccess() ) { "YouTube answered ${response.status}" }
    }

    suspend fun accountInfo(): Result<AccountInfo> = runCatching {
        innerTube.accountMenu( YouTubeClient.WEB_REMIX )
                 .body<AccountMenuResponse>()
                 .actions
                 .firstNotNullOfOrNull { it.openPopupAction }
                 ?.popup
                 ?.multiPageMenuRenderer
                 ?.header
                 ?.activeAccountHeaderRenderer
                 ?.toAccountInfo()
                 ?: throw NoSuchElementException( "Account info is missing from response" )
    }

    /**
     * Fetch items (albums, artists and playlists) from user's YouTube Music library.
     */
    suspend fun libraryItems(): Result<List<LibraryItem>> = runCatching {
        innerTube.browse( YouTubeClient.WEB_REMIX, browseId = LIBRARY_BROWSE_ID, setLogin = true )
                 .body<JsonElement>()
                 .findAll( "musicTwoRowItemRenderer" )
                 .mapNotNull( ::parseLibraryItem )
                 .toList()
    }

    //<editor-fold desc="Library parser">
    sealed interface LibraryItem {
        val id: String
        val title: String
        val thumbnail: String?

        data class Album(
            override val id: String,
            override val title: String,
            override val thumbnail: String?,
            val year: String?,
            val artists: List<String>,
            val playlistId: String?
        ): LibraryItem {
            val shareLink: String
                get() = playlistId?.let { "https://music.youtube.com/playlist?list=$it" }
                        ?: "https://music.youtube.com/browse/$id"
        }

        data class Artist(
            override val id: String,
            override val title: String,
            override val thumbnail: String?
        ): LibraryItem

        data class Playlist(
            override val id: String,
            override val title: String,
            override val thumbnail: String?,
            val songCountText: String?
        ): LibraryItem
    }

    private fun JsonElement.findAll( key: String ): Sequence<JsonObject> = sequence {
        when( this@findAll ) {
            is JsonObject -> forEach { (k, v) ->
                if( k == key && v is JsonObject )
                    yield( v )
                else
                    yieldAll( v.findAll( key ) )
            }
            is JsonArray -> forEach { yieldAll( it.findAll( key ) ) }
            else -> {}
        }
    }

    private fun JsonElement?.obj( vararg path: String ): JsonObject? =
        path.fold( this as? JsonObject ) { acc, key -> acc?.get( key ) as? JsonObject }

    private fun JsonObject.texts( key: String ): List<String> =
        (this[key].obj()?.get( "runs" ) as? JsonArray)
            ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
            .orEmpty()

    private fun parseLibraryItem( renderer: JsonObject ): LibraryItem? {
        val browseEndpoint = renderer.obj( "navigationEndpoint", "browseEndpoint" ) ?: return null
        val browseId = browseEndpoint["browseId"]?.jsonPrimitive?.contentOrNull ?: return null
        val pageType = browseEndpoint.obj( "browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig" )
                                    ?.get( "pageType" )?.jsonPrimitive?.contentOrNull
        val titles = renderer.texts( "title" )
        val title = titles.firstOrNull() ?: return null
        val subtitles = renderer.texts( "subtitle" )
        val thumbnail = renderer.obj( "thumbnailRenderer", "musicThumbnailRenderer", "thumbnail" )
                                ?.get( "thumbnails" )?.let { it as? JsonArray }
                                ?.lastOrNull()?.jsonObject?.get( "url" )?.jsonPrimitive?.contentOrNull

        return when( pageType ) {
            "MUSIC_PAGE_TYPE_ALBUM", "MUSIC_PAGE_TYPE_AUDIOBOOK" ->
                LibraryItem.Album(
                    id = browseId,
                    title = title,
                    thumbnail = thumbnail,
                    year = subtitles.lastOrNull()?.takeIf { it.toIntOrNull() != null },
                    // Subtitle looks like: [type, " • ", artist, " • ", year]
                    artists = subtitles.drop( 1 ).filter { it.isNotBlank() && it != " • " && it.toIntOrNull() == null },
                    playlistId = renderer["thumbnailOverlay"]
                                         ?.findAll( "watchPlaylistEndpoint" )
                                         ?.firstOrNull()
                                         ?.get( "playlistId" )?.jsonPrimitive?.contentOrNull
                )
            "MUSIC_PAGE_TYPE_PLAYLIST" ->
                LibraryItem.Playlist(
                    id = browseId.removePrefix( "VL" ),
                    title = title,
                    thumbnail = thumbnail,
                    songCountText = subtitles.lastOrNull()
                )
            // Podcast hosts use USER_CHANNEL
            "MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL" ->
                LibraryItem.Artist(
                    id = browseId,
                    title = titles.lastOrNull() ?: title,
                    thumbnail = thumbnail
                )
            else -> null
        }
    }
    //</editor-fold>

    /**
     * Bridge to Kreate's WebView-based PO token generator.
     */
    private object WebViewTokenProvider: TokenProvider {

        private val generator by lazy { PoTokenGenerator( get<Context>() ) }

        suspend fun reset() = generator.reset()

        override val capabilities = TokenProviderCapabilities(
            providers = setOf( PoTokenProviderKind.WEB_BOTGUARD ),
            usesWebView = true
        )

        override suspend fun getPoToken( videoId: String, visitorData: String, cookie: String? ): InnerTubePoToken? =
            try {
                withContext( Dispatchers.IO ) {
                    generator.getWebClientPoToken( videoId, visitorData )
                }?.let {
                    InnerTubePoToken( it.playerRequestPoToken, it.streamingDataPoToken, visitorData )
                }
            } catch( e: CancellationException ) {
                throw e
            } catch( e: Exception ) {
                logger.w( e ) { "Failed to generate PO token" }
                null
            }
    }
}
