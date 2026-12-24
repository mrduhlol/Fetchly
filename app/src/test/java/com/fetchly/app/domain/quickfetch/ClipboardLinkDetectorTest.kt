package com.fetchly.app.domain.quickfetch

import com.fetchly.app.domain.smartlink.LinkIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ClipboardLinkDetectorTest {
    @Test
    fun extractsSupportedMediaUrlFromNoisyClipboardText() {
        val detector = ClipboardLinkDetector()
        val detected = detector.detect("Check this out! https://youtu.be/dQw4w9WgXcQ?si=abc123&t=42 awesome")
        assertNotNull(detected)
        assertEquals("https://youtu.be/dQw4w9WgXcQ?t=42", detected!!.cleanedUrl)
        assertEquals("YouTube", detected.platformName)
        assertEquals(LinkIntent.VIDEO, detected.intent)
    }

    @Test
    fun avoidsDuplicatePromptsEvenWhenTrackingParamsDiffer() {
        val detector = ClipboardLinkDetector()
        val first = detector.detect("https://youtu.be/abc123?si=first")
        assertNotNull(first)
        assertNull(detector.detect("https://youtu.be/abc123?si=second"))
        assertNull(detector.detect("https://youtu.be/abc123"))

        detector.resetSession()
        assertNotNull(detector.detect("https://youtu.be/abc123?si=third"))
    }

    @Test
    fun suppressesDismissedAndFetchedUrls() {
        val detector = ClipboardLinkDetector()
        detector.dismiss("https://soundcloud.com/artist/track")
        assertNull(detector.detect("https://soundcloud.com/artist/track?utm_source=share"))

        detector.markFetched("https://cdn.example.com/clip.mp4")
        assertNull(detector.detect("https://cdn.example.com/clip.mp4"))
    }

    @Test
    fun rejectsPrivateLocalAndNonMediaLinks() {
        val detector = ClipboardLinkDetector()
        assertNull(detector.detect("http://127.0.0.1/video.mp4"))
        assertNull(detector.detect("http://localhost:8080/video.mp4"))
        assertNull(detector.detect("http://192.168.1.10/song.mp3"))
        assertNull(detector.detect("https://example.com/about"))
        assertNull(detector.detect("just some plain text without links"))
    }

    @Test
    fun detectsDirectMediaAndExtraPlatforms() {
        val detector = ClipboardLinkDetector()
        val mp3 = detector.detect("https://cdn.example.com/audio/song.mp3")
        assertNotNull(mp3)
        assertEquals("Direct file", mp3!!.platformName)
        assertEquals(LinkIntent.AUDIO, mp3.intent)

        val vimeo = detector.detect("https://vimeo.com/123456789")
        assertNotNull(vimeo)
        assertEquals("Vimeo", vimeo!!.platformName)
        assertEquals(LinkIntent.VIDEO, vimeo.intent)
    }
}
