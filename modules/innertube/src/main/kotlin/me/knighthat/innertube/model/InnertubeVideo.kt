package me.knighthat.innertube.model

import me.knighthat.innertube.response.Runs

/**
 * A music video, a live or a session. Kept apart from [InnertubeSong] so that
 * it never ends up among an artist's songs (play, shuffle, library).
 */
interface InnertubeVideo: InnertubeItem {

    /**
     * Artists with a page, a video from a regular channel has none
     */
    val artists: List<Runs.Run>

    /**
     * All authors listed in 1 line, with delimiter in between
     */
    val artistsText: String
}
