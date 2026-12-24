package com.fetchly.app.domain.extras

/**
 * How subtitles should be handled during a yt-dlp download.
 */
enum class SubtitleMode(val wireValue: String, val label: String) {
    NONE("none", "Off"),
    EMBED("embed", "Embed in video"),
    SRT("srt", "Sidecar .srt"),
    VTT("vtt", "Sidecar .vtt");

    companion object {
        fun fromWire(value: String?): SubtitleMode {
            val normalized = value?.trim()?.lowercase()
            return entries.firstOrNull { it.wireValue == normalized } ?: EMBED
        }
    }
}

/**
 * Supported SponsorBlock segment categories that can be removed on download.
 */
enum class SponsorBlockCategory(val wireValue: String, val label: String) {
    SPONSOR("sponsor", "Sponsor"),
    INTRO("intro", "Intro"),
    OUTRO("outro", "Outro"),
    SELF_PROMO("selfpromo", "Self-promo");

    companion object {
        fun fromWire(value: String?): SponsorBlockCategory? {
            val normalized = value?.trim()?.lowercase()
            return entries.firstOrNull { it.wireValue == normalized }
        }
    }
}

/**
 * User configuration for subtitles, chapter embedding, and SponsorBlock removal.
 */
data class MediaExtrasConfig(
    val subtitlesEnabled: Boolean = false,
    val subtitleLanguage: String = DEFAULT_SUBTITLE_LANGUAGE,
    val subtitleMode: SubtitleMode = SubtitleMode.EMBED,
    val embedChapters: Boolean = false,
    val sponsorBlockCategories: Set<SponsorBlockCategory> = emptySet(),
) {
    val effectiveSubtitleMode: SubtitleMode
        get() = if (subtitlesEnabled) subtitleMode else SubtitleMode.NONE

    val normalizedLanguage: String
        get() = sanitizeLanguageCode(subtitleLanguage)

    val hasAnyEnabled: Boolean
        get() = (subtitlesEnabled && subtitleMode != SubtitleMode.NONE) ||
            embedChapters ||
            sponsorBlockCategories.isNotEmpty()

    companion object {
        const val DEFAULT_SUBTITLE_LANGUAGE = "en"
        val DEFAULT = MediaExtrasConfig()
        val COMMON_LANGUAGES = listOf("en", "es", "fr", "de", "ja", "ko", "pt", "hi", "ar", "zh")

        private val LANG_TOKEN_REGEX = Regex("^[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,8})*$")

        fun sanitizeLanguageCode(raw: String?): String {
            if (raw.isNullOrBlank()) return DEFAULT_SUBTITLE_LANGUAGE
            val valid = raw.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() && (it.equals("all", ignoreCase = true) || LANG_TOKEN_REGEX.matches(it)) }
                .map { if (it.equals("all", ignoreCase = true)) "all" else it }
                .distinct()
            return if (valid.isEmpty()) DEFAULT_SUBTITLE_LANGUAGE else valid.joinToString(",")
        }
    }
}
