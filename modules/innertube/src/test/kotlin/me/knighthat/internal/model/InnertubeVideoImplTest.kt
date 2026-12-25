package me.knighthat.internal.model

import me.knighthat.innertube.JSON
import me.knighthat.innertube.model.InnertubeSong
import me.knighthat.innertube.model.InnertubeVideo
import me.knighthat.innertube.readResource
import me.knighthat.internal.response.BrowseResponseImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InnertubeVideoImplTest {

    @Test
    fun testVideosOfAnArtist() {
        val response = JSON.decodeFromString<BrowseResponseImpl>( readResource( "ytm/browse/artist_browseResponse.json" ) )
        val sections = InnertubeArtistImpl.from( response ).sections

        val videos = sections.single { it.title == "Videos" }
        assertEquals( 10, videos.contents.size )
        assertTrue( videos.contents.all { it is InnertubeVideo } )
        // They must stay out of what plays or saves the artist's songs
        assertFalse( videos.contents.any { it is InnertubeSong } )

        val first = videos.contents.first() as InnertubeVideo
        assertEquals( "sNY_2TEmzho", first.id )
        assertEquals( "luther", first.name )
        assertEquals( "Kendrick Lamar & SZA", first.artistsText )
        assertTrue( first.thumbnails.isNotEmpty() )
    }
}
