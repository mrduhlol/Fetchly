package com.fetchly.app.domain.quickfetch

import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.platform.PlatformDetector
import com.fetchly.app.domain.security.UrlSecurity
import com.fetchly.app.domain.security.UrlValidation
import com.fetchly.app.domain.smartlink.LinkIntent
import com.fetchly.app.domain.smartlink.ParsedMediaLink
import com.fetchly.app.domain.smartlink.SmartLinkParser

data class DetectedClipboardLink(
    val rawUrl: String,
    val cleanedUrl: String,
    val platformName: String,
    val intent: LinkIntent,
)

/**
 * Extracts and validates supported public media URLs from clipboard text while
 * suppressing duplicate prompts for links already surfaced or dismissed.
 */
class ClipboardLinkDetector {
    private val seenUrls = mutableSetOf<String>()

    /**
     * Returns the first supported, public media URL found in [clipboardText] that
     * has not already been prompted, fetched, or dismissed in this session.
     */
    fun detect(clipboardText: String?): DetectedClipboardLink? {
        if (clipboardText.isNullOrBlank()) return null
        val parsed = SmartLinkParser.parse(clipboardText)
        for (link in parsed.links) {
            if (!isSupportedPublicMedia(link)) continue
            if (!seenUrls.add(link.cleanedUrl)) continue
            return DetectedClipboardLink(
                rawUrl = link.originalUrl,
                cleanedUrl = link.cleanedUrl,
                platformName = link.platformName,
                intent = link.intent,
            )
        }
        return null
    }

    fun dismiss(cleanedUrl: String) {
        seenUrls.add(cleanedUrl)
    }

    fun markFetched(cleanedUrl: String) {
        seenUrls.add(cleanedUrl)
    }

    fun resetSession() {
        seenUrls.clear()
    }

    private fun isSupportedPublicMedia(link: ParsedMediaLink): Boolean {
        if (UrlSecurity.validate(link.cleanedUrl) !is UrlValidation.Valid) return false
        val platform = PlatformDetector.detect(link.cleanedUrl)
        if (platform != Platform.OTHER) return true
        if (link.platformName in EXTRA_SUPPORTED_PLATFORMS) return true
        return link.intent != LinkIntent.UNKNOWN
    }

    companion object {
        private val EXTRA_SUPPORTED_PLATFORMS = setOf("SoundCloud", "Spotify", "Vimeo")
    }
}
