package com.lagradost.cloudstream3.ui.social

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a downloaded file is called on screen.
 *
 * A file name is not a title: «محاضرة.mp4» on a card reads as a file rather than a video, and the
 * header carried a whole name with its extension, which he would have seen straight away.
 */
class SocialNameTest {

    @Test
    fun `a media extension is not part of the name`() {
        assertEquals("محاضرة الفيزياء", SocialDownloadFragment.displayName("محاضرة الفيزياء.mp4"))
        assertEquals("clip", SocialDownloadFragment.displayName("clip.MKV"))
        assertEquals("track", SocialDownloadFragment.displayName("track.m4a"))
        assertEquals("voice", SocialDownloadFragment.displayName("voice.webm"))
    }

    @Test
    fun `a separator left behind by the extension goes too`() {
        assertEquals("video", SocialDownloadFragment.displayName("video.mp4 -"))
        assertEquals("video", SocialDownloadFragment.displayName("video.mp4_"))
    }

    @Test
    fun `a name that is not a media file keeps its own dots`() {
        assertEquals("S01E02.1080p", SocialDownloadFragment.displayName("S01E02.1080p"))
        // Only a media extension goes: a name that is not a video keeps whatever it ends with.
        assertEquals("notes.txt", SocialDownloadFragment.displayName("notes.txt"))
    }
}
