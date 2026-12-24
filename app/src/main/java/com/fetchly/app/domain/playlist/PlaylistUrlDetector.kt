package com.fetchly.app.domain.playlist

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

object PlaylistUrlDetector {

    private val youtubeChannelRegex = Regex(
        "^/(@[^/]+|channel/[^/]+|c/[^/]+|user/[^/]+)(/(videos|shorts|streams|playlists|releases))?/?$",
        RegexOption.IGNORE_CASE,
    )

    fun isPlaylistOrChannelUrl(rawUrl: String): Boolean {
        val uri = parseHttpUri(rawUrl) ?: return false
        val host = uri.host?.lowercase() ?: return false
        val path = uri.rawPath.orEmpty()

        if (isYouTubeHost(host)) {
            if (path.trimEnd('/').equals("/playlist", ignoreCase = true)) return true
            if (extractQueryParam(uri.rawQuery, "list") != null) return true
            if (youtubeChannelRegex.matches(path)) return true
            return false
        }

        if (host == "soundcloud.com" || host.endsWith(".soundcloud.com")) {
            return path.lowercase().contains("/sets/")
        }

        if (host == "bandcamp.com" || host.endsWith(".bandcamp.com")) {
            return path.lowercase().contains("/album/")
        }

        if (host == "vimeo.com" || host.endsWith(".vimeo.com")) {
            val lower = path.lowercase()
            return lower.contains("/album/") || lower.contains("/showcase/")
        }

        if (host == "twitch.tv" || host.endsWith(".twitch.tv")) {
            return path.lowercase().contains("/collections/")
        }

        return false
    }

    fun extractPlaylistId(rawUrl: String): String? {
        val uri = parseHttpUri(rawUrl) ?: return null
        return extractQueryParam(uri.rawQuery, "list")
    }

    private fun parseHttpUri(rawUrl: String): URI? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        return uri
    }

    private fun isYouTubeHost(host: String): Boolean =
        host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")

    private fun extractQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        return rawQuery.split('&').firstNotNullOfOrNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@firstNotNullOfOrNull null
            val k = decode(pair.substring(0, idx))
            if (!k.equals(key, ignoreCase = true)) return@firstNotNullOfOrNull null
            decode(pair.substring(idx + 1)).trim().takeIf { it.isNotEmpty() }
        }
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
}
