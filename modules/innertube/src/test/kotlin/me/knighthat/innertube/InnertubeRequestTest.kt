package me.knighthat.innertube

import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.knighthat.innertube.request.Localization
import me.knighthat.internal.InnertubeImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

class InnertubeRequestTest {

    @Test
    suspend fun testSearchSuggestionRequest() {
        lateinit var sent: HttpRequestData
        val innertube = InnertubeImpl().apply {
            setProvider(
                InnertubeProvider.recorded { request ->
                    sent = request
                    readResource( "ytm/search_suggestions/endpoint_response.json" )
                }
            )
        }

        innertube.searchSuggestion( Localization.EN_US, "million dollar baby" ).getOrThrow()

        assertEquals( "music.youtube.com", sent.url.host )
        assertEquals( "/${Endpoints.SEARCH_SUGGESTIONS}", sent.url.encodedPath )
        assertEquals( Constants.YOUTUBE_MUSIC_URL, sent.headers["X-Origin"] )
        assertFalse( sent.headers["X-YouTube-Client-Version"].isNullOrBlank() )

        val body = JSON.parseToJsonElement( sent.body.toByteArray().decodeToString() ).jsonObject
        assertEquals( "million dollar baby", body.getValue( "input" ).jsonPrimitive.content )
        assertTrue( "context" in body )
    }

    /** Run with `./gradlew :innertube:test -PnetworkTests` */
    @Test
    @Tag("network")
    suspend fun testSearchSuggestionFromYouTube() {
        val innertube = InnertubeImpl().apply { setProvider( InnertubeProvider.live() ) }

        innertube.searchSuggestion( Localization.EN_US, "million dollar baby" ).getOrThrow()
    }

    /** Run with `./gradlew :innertube:test -PnetworkTests` */
    @Test
    @Tag("network")
    suspend fun testSongInfoFromYouTube() {
        val innertube = InnertubeImpl().apply { setProvider( InnertubeProvider.live() ) }

        innertube.songInfo( "lYBUbBu4W08", Localization.EN_US ).getOrThrow()
    }
}
