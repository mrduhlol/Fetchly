package com.fetchly.app.domain.smartlink

import com.fetchly.app.domain.platform.PlatformDetector
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

enum class LinkIntent { VIDEO, SHORT_OR_REEL, AUDIO, GALLERY, PLAYLIST, DIRECT_MEDIA, UNKNOWN }

data class ParsedMediaLink(
    val originalUrl: String,
    val cleanedUrl: String,
    val platformName: String,
    val intent: LinkIntent,
    val startSeconds: Long?,
)

data class SmartParseResult(
    val links: List<ParsedMediaLink>,
    val trackingParamsRemoved: Int,
    val duplicatesRemoved: Int,
)

object SmartLinkParser {
    private val urls = Regex("""(?i)https?://[^\s\p{Z}<>"`“”‘’|]+""")
    private val separator = Regex("""(?i)[,;]+(?=https?://)""")
    private val tracking = setOf("si", "igsh", "fbclid", "gclid", "ref", "feature", "s", "pp")
    private val duration = Regex("""(?i)(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?""")
    private val audio = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
    private val direct = setOf(
        "mp4", "m4v", "webm", "mkv", "mov", "avi", "m3u8", "mpd",
        "jpg", "jpeg", "png", "gif", "webp", "avif",
    )

    /** Counts removed parameters even on later occurrences of an already seen link. */
    fun parse(text: String): SmartParseResult {
        val links = mutableListOf<ParsedMediaLink>()
        val seen = mutableSetOf<String>()
        var removed = 0
        var duplicates = 0
        for (match in urls.findAll(text)) {
            for (part in separator.split(match.value)) {
                val raw = trimWrapping(part)
                val uri = try {
                    URI(raw)
                } catch (_: URISyntaxException) {
                    continue
                }
                val host = uri.host?.lowercase()?.removeSuffix(".") ?: continue
                val params = uri.rawQuery?.split('&').orEmpty().filterNot {
                    val name = decode(it.substringBefore('=')).lowercase()
                    val discard = name.startsWith("utm_") || name in tracking
                    if (discard) removed++
                    discard
                }
                // Keep encoded values, repeated keys and parameter order intact.
                val cleaned = buildString {
                    append(raw.substringBefore('#').substringBefore('?'))
                    if (params.isNotEmpty()) append(params.joinToString("&", prefix = "?"))
                    uri.rawFragment?.let { append('#').append(it) }
                }
                if (!seen.add(cleaned)) {
                    duplicates++
                    continue
                }
                val keys = params.map { decode(it.substringBefore('=')).lowercase() }
                val start = (params + uri.rawFragment.orEmpty().split('&')).firstNotNullOfOrNull {
                    when (decode(it.substringBefore('=')).lowercase()) {
                        "t", "start" -> seconds(decode(it.substringAfter('=', "")))
                        else -> null
                    }
                }
                val platform = when {
                    host.isDomain("soundcloud.com") -> "SoundCloud"
                    host.isDomain("spotify.com") -> "Spotify"
                    host.isDomain("vimeo.com") -> "Vimeo"
                    else -> PlatformDetector.label(PlatformDetector.detect(cleaned))
                }
                val path = uri.path.orEmpty().lowercase()
                val ext = path.substringAfterLast('/').substringAfterLast('.', "")
                val intent = when {
                    ext in audio -> LinkIntent.AUDIO
                    ext in direct -> LinkIntent.DIRECT_MEDIA
                    platform == "YouTube" -> when {
                        path.startsWith("/shorts/") -> LinkIntent.SHORT_OR_REEL
                        "list" in keys || path == "/playlist" -> LinkIntent.PLAYLIST
                        host == "music.youtube.com" -> LinkIntent.AUDIO
                        host.removePrefix("www.") == "youtu.be" || "v" in keys ||
                            path.startsWith("/live/") || path.startsWith("/embed/") -> LinkIntent.VIDEO
                        else -> LinkIntent.UNKNOWN
                    }
                    platform == "TikTok" -> LinkIntent.SHORT_OR_REEL
                    platform in setOf("Instagram", "Facebook") &&
                        (path.startsWith("/reel/") || path.startsWith("/reels/")) -> LinkIntent.SHORT_OR_REEL
                    platform == "Instagram" && path.startsWith("/p/") -> LinkIntent.GALLERY
                    platform == "Reddit" && path.startsWith("/gallery/") -> LinkIntent.GALLERY
                    platform == "SoundCloud" || platform == "Spotify" ->
                        if ("/sets/" in path || "/playlist/" in path) LinkIntent.PLAYLIST else LinkIntent.AUDIO
                    platform == "Vimeo" || host.removePrefix("www.") == "fb.watch" ||
                        (platform == "Facebook" && ("/videos/" in path || path.startsWith("/watch"))) ||
                        (platform == "X / Twitter" && "/status/" in path) -> LinkIntent.VIDEO
                    else -> LinkIntent.UNKNOWN
                }
                links += ParsedMediaLink(raw, cleaned, platform, intent, start)
            }
        }
        return SmartParseResult(links, removed, duplicates)
    }

    private fun String.isDomain(domain: String) = this == domain || endsWith(".$domain")

    private fun decode(value: String) = URLDecoder.decode(value, "UTF-8")

    private fun trimWrapping(value: String): String {
        val pairs = mapOf(')' to '(', ']' to '[', '}' to '{')
        val excess = pairs.mapValues { (close, open) -> value.count { it == close } - value.count { it == open } }
            .toMutableMap()
        return value.trimEnd { char ->
            when {
                char in ".,;:!?'*…。！，" -> true
                excess.getOrDefault(char, 0) > 0 -> {
                    excess[char] = excess.getValue(char) - 1
                    true
                }
                else -> false
            }
        }
    }

    private fun seconds(value: String): Long? {
        if (value.isEmpty()) return null
        if (value.all { it in '0'..'9' }) return value.toLongOrNull()
        val match = duration.matchEntire(value) ?: return null
        var total = 0L
        for (group in match.groupValues.drop(1)) {
            val amount = if (group.isEmpty()) 0L else group.toLongOrNull() ?: return null
            if (total > (Long.MAX_VALUE - amount) / 60) return null
            total = total * 60 + amount
        }
        return total
    }
}
