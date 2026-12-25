package me.knighthat.internal.model

import kotlinx.serialization.Serializable
import me.knighthat.innertube.model.InnertubeVideo
import me.knighthat.innertube.response.MusicTwoRowItemRenderer
import me.knighthat.innertube.response.Runs
import me.knighthat.innertube.response.Thumbnails

@Serializable
internal data class InnertubeVideoImpl(
    override val id: String,
    override val name: String,
    override val thumbnails: List<Thumbnails.Thumbnail>,
    override val artists: List<Runs.Run>,
    override val artistsText: String
): InnertubeVideo {

    companion object {

        private const val SEPARATOR = " • "

        fun from( renderer: MusicTwoRowItemRenderer ): InnertubeVideo =
            InnertubeVideoImpl(
                // [id] must not be null under any circumstances
                renderer.navigationEndpoint.watchEndpoint!!.videoId,
                renderer.title.firstText,
                renderer.thumbnailRenderer.toThumbnailList(),
                renderer.subtitle.extractArtistAndAlbum().artists,
                // "Kendrick Lamar & SZA • 20M views"
                renderer.subtitle
                        .runs
                        .joinToString( "" ) { it.text }
                        .substringBeforeLast( SEPARATOR )
            )
    }
}
