package com.fetchly.app.domain.smartlink

import com.fetchly.app.domain.platform.PlatformDetector
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.util.Locale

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
    const val MAX_INPUT_LENGTH = 256 * 1024

    private val urls = Regex("""(?i)https?://[^\s\p{Z}<>"`“”‘’|]+""")
    private val globalTracking = setOf("igsh", "fbclid", "gclid")
    private val platformScopedTracking = setOf("si", "ref", "feature", "s", "pp")
    private val knownTrackingDomains = setOf(
        "youtube.com", "youtu.be",
        "tiktok.com",
        "x.com", "twitter.com", "t.co",
        "instagram.com",
        "facebook.com", "fb.com", "fb.watch",
        "reddit.com",
        "pinterest.com", "pin.it",
        "linkedin.com", "lnkd.in",
        "soundcloud.com",
        "spotify.com",
        "vimeo.com",
    )
    private val duration = Regex("""(?i)(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?""")
    private val audio = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
    private val direct = setOf(
        "mp4", "m4v", "webm", "mkv", "mov", "avi", "m3u8", "mpd",
        "jpg", "jpeg", "png", "gif", "webp", "avif",
    )

    /** Counts removed parameters even on later occurrences of an already seen link. */
    fun parse(text: String): SmartParseResult {
        val bounded = boundInput(text)
        val trimmedStart = bounded.indexOfFirst { !it.isWhitespace() }
        if (trimmedStart < 0) return SmartParseResult(emptyList(), 0, 0)
        val trimmedEnd = bounded.indexOfLast { !it.isWhitespace() } + 1

        val links = mutableListOf<ParsedMediaLink>()
        val seen = mutableSetOf<String>()
        var removed = 0
        var duplicates = 0
        for (match in urls.findAll(bounded)) {
            val slices = splitConcatenatedUrls(match.value, match.range.first)
            for (slice in slices) {
                val raw = trimWrapping(
                    source = bounded,
                    slice = slice,
                    isSingleSlice = slices.size == 1,
                    trimmedStart = trimmedStart,
                    trimmedEnd = trimmedEnd,
                )
                val uri = try {
                    URI(raw)
                } catch (_: URISyntaxException) {
                    continue
                }
                val host = uri.host?.lowercase(Locale.ROOT) ?: continue
                val path = uri.path.orEmpty().lowercase(Locale.ROOT)
                val ext = path.substringAfterLast('/').substringAfterLast('.', "")
                val isDirectAsset = ext in audio || ext in direct
                val stripPlatformTracking = !isDirectAsset && knownTrackingDomains.any { host.isDomain(it) }

                val params = uri.rawQuery?.split('&').orEmpty().filterNot {
                    val name = decode(it.substringBefore('=')).lowercase(Locale.ROOT)
                    val discard = name.startsWith("utm_") || name in globalTracking ||
                        (stripPlatformTracking && name in platformScopedTracking)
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
                val keys = params.map { decode(it.substringBefore('=')) }
                val start = (params + uri.rawFragment.orEmpty().split('&')).firstNotNullOfOrNull {
                    when (decode(it.substringBefore('='))) {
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
                    platform == "Vimeo" || host == "fb.watch" ||
                        (platform == "Facebook" && ("/videos/" in path || path.startsWith("/watch"))) ||
                        (platform == "X / Twitter" && "/status/" in path) -> LinkIntent.VIDEO
                    else -> LinkIntent.UNKNOWN
                }
                links += ParsedMediaLink(raw, cleaned, platform, intent, start)
            }
        }
        return SmartParseResult(links, removed, duplicates)
    }

    private fun boundInput(text: String): String {
        if (text.length <= MAX_INPUT_LENGTH) return text
        val cut = if (text[MAX_INPUT_LENGTH - 1].isHighSurrogate()) MAX_INPUT_LENGTH - 1 else MAX_INPUT_LENGTH
        return text.substring(0, cut)
    }

    private data class UrlSlice(
        val text: String,
        val startInInput: Int,
        val endInInput: Int,
    )

    /** Linear scan splitting `[,;]+` runs only when immediately followed by `https?://`. */
    private fun splitConcatenatedUrls(token: String, baseOffset: Int): List<UrlSlice> {
        val slices = mutableListOf<UrlSlice>()
        var segmentStart = 0
        var i = 0
        while (i < token.length) {
            val ch = token[i]
            if (ch == ',' || ch == ';') {
                var j = i + 1
                while (j < token.length && (token[j] == ',' || token[j] == ';')) {
                    j++
                }
                if (startsWithHttpScheme(token, j)) {
                    if (i > segmentStart) {
                        slices += UrlSlice(
                            text = token.substring(segmentStart, i),
                            startInInput = baseOffset + segmentStart,
                            endInInput = baseOffset + i,
                        )
                    }
                    segmentStart = j
                    i = j
                    continue
                }
                i = j
            } else {
                i++
            }
        }
        if (segmentStart < token.length) {
            slices += UrlSlice(
                text = token.substring(segmentStart),
                startInInput = baseOffset + segmentStart,
                endInInput = baseOffset + token.length,
            )
        }
        return slices
    }

    private fun startsWithHttpScheme(text: String, offset: Int): Boolean =
        text.regionMatches(offset, "https://", 0, 8, ignoreCase = true) ||
            text.regionMatches(offset, "http://", 0, 7, ignoreCase = true)

    private fun String.isDomain(domain: String) = this == domain || endsWith(".$domain")

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun trimWrapping(
        source: String,
        slice: UrlSlice,
        isSingleSlice: Boolean,
        trimmedStart: Int,
        trimmedEnd: Int,
    ): String {
        val value = slice.text
        val isStandalone = isSingleSlice &&
            slice.startInInput == trimmedStart &&
            slice.endInInput == trimmedEnd
        val isExplicitlyDelimited = isSingleSlice &&
            isEnclosedByExplicitDelimiter(source, slice.startInInput, slice.endInInput)

        if (isStandalone || isExplicitlyDelimited) {
            return value.trimEnd { it in "…。！，" }
        }

        val pairs = mapOf(')' to '(', ']' to '[', '}' to '{')
        val excess = pairs.mapValues { (close, open) ->
            (value.count { it == close } - value.count { it == open }).coerceAtLeast(0)
        }.toMutableMap()

        var leadingStars = 0
        var leadingQuotes = 0
        var idx = slice.startInInput - 1
        while (idx >= 0 && source[idx] in "([{'*") {
            when (source[idx]) {
                '*' -> leadingStars++
                '\'' -> leadingQuotes++
            }
            idx--
        }
        if (leadingQuotes == 0 && hasUnclosedLeadingQuote(source, slice.startInInput) &&
            value.count { it == '\'' } % 2 == 1
        ) {
            leadingQuotes = 1
        }
        if (leadingStars == 0 && hasUnclosedLeadingStar(source, slice.startInInput) &&
            value.count { it == '*' } % 2 == 1
        ) {
            leadingStars = 1
        }

        return value.trimEnd { char ->
            when {
                char in ".,;:!?…。！，" -> true
                char == '*' && leadingStars > 0 -> {
                    leadingStars--
                    true
                }
                char == '\'' && leadingQuotes > 0 -> {
                    leadingQuotes--
                    true
                }
                excess.getOrDefault(char, 0) > 0 -> {
                    excess[char] = excess.getValue(char) - 1
                    true
                }
                else -> false
            }
        }
    }

    private fun isEnclosedByExplicitDelimiter(source: String, start: Int, end: Int): Boolean {
        if (start <= 0 || end >= source.length) return false
        val open = source[start - 1]
        val close = source[end]
        return (open == '<' && close == '>') ||
            (open == '"' && close == '"') ||
            (open == '`' && close == '`') ||
            (open == '“' && close == '”')
    }

    private fun hasUnclosedLeadingQuote(source: String, urlStart: Int): Boolean {
        val lineStart = source.lastIndexOf('\n', (urlStart - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        var openQuotes = 0
        for (i in lineStart until urlStart) {
            if (source[i] == '\'') {
                val prevIsWord = i > lineStart && source[i - 1].isLetterOrDigit()
                val nextIsWord = i + 1 < urlStart && source[i + 1].isLetterOrDigit()
                if (prevIsWord && nextIsWord) continue // Contraction like "Don't"
                openQuotes = 1 - openQuotes
            }
        }
        return openQuotes == 1
    }

    private fun hasUnclosedLeadingStar(source: String, urlStart: Int): Boolean {
        val lineStart = source.lastIndexOf('\n', (urlStart - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        var stars = 0
        for (i in lineStart until urlStart) {
            if (source[i] == '*') stars++
        }
        return stars % 2 == 1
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
