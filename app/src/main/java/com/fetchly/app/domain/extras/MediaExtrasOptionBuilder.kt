package com.fetchly.app.domain.extras

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds Python-bridge payloads, JSON strings, and diagnostic yt-dlp CLI flags
 * from a [MediaExtrasConfig].
 */
object MediaExtrasOptionBuilder {

    /**
     * Converts [config] into a JSON string accepted by Python's
     * `media_extras.merge_media_extras(ydl_opts, extras_json)`.
     */
    fun toJson(config: MediaExtrasConfig): String {
        val obj = JSONObject()
        val effectiveMode = config.effectiveSubtitleMode
        val subsActive = config.subtitlesEnabled && effectiveMode != SubtitleMode.NONE
        obj.put("subtitles_enabled", subsActive)
        obj.put("subtitle_lang", config.normalizedLanguage)
        obj.put("subtitle_mode", effectiveMode.wireValue)
        obj.put("embed_chapters", config.embedChapters)
        val categories = JSONArray()
        SponsorBlockCategory.entries
            .filter { it in config.sponsorBlockCategories }
            .forEach { categories.put(it.wireValue) }
        obj.put("sponsorblock_categories", categories)
        return obj.toString()
    }

    /**
     * Parses a JSON string produced by [toJson] back into a [MediaExtrasConfig].
     * Malformed or null inputs safely fall back to [MediaExtrasConfig.DEFAULT].
     */
    fun fromJson(raw: String?): MediaExtrasConfig {
        if (raw.isNullOrBlank()) return MediaExtrasConfig.DEFAULT
        return runCatching {
            val obj = JSONObject(raw)
            val rawMode = SubtitleMode.fromWire(obj.optString("subtitle_mode", SubtitleMode.EMBED.wireValue))
            val subsEnabled = obj.optBoolean("subtitles_enabled", false) && rawMode != SubtitleMode.NONE
            val lang = MediaExtrasConfig.sanitizeLanguageCode(
                obj.optString("subtitle_lang", MediaExtrasConfig.DEFAULT_SUBTITLE_LANGUAGE)
            )
            val embedChapters = obj.optBoolean("embed_chapters", false)
            val sbArray = obj.optJSONArray("sponsorblock_categories")
            val sbSet = buildSet {
                if (sbArray != null) {
                    for (i in 0 until sbArray.length()) {
                        SponsorBlockCategory.fromWire(sbArray.optString(i))?.let(::add)
                    }
                }
            }
            MediaExtrasConfig(
                subtitlesEnabled = subsEnabled,
                subtitleLanguage = lang,
                subtitleMode = if (rawMode == SubtitleMode.NONE) SubtitleMode.EMBED else rawMode,
                embedChapters = embedChapters,
                sponsorBlockCategories = sbSet,
            )
        }.getOrDefault(MediaExtrasConfig.DEFAULT)
    }

    /**
     * Converts [config] into a plain Map suitable for Chaquopy or structured logging.
     */
    fun toPythonArgsMap(config: MediaExtrasConfig): Map<String, Any> {
        val effectiveMode = config.effectiveSubtitleMode
        val subsActive = config.subtitlesEnabled && effectiveMode != SubtitleMode.NONE
        val orderedCats = SponsorBlockCategory.entries
            .filter { it in config.sponsorBlockCategories }
            .map { it.wireValue }
        return mapOf(
            "subtitles_enabled" to subsActive,
            "subtitle_lang" to config.normalizedLanguage,
            "subtitle_mode" to effectiveMode.wireValue,
            "embed_chapters" to config.embedChapters,
            "sponsorblock_categories" to orderedCats,
        )
    }

    /**
     * Produces equivalent yt-dlp CLI flags for diagnostics and UI summaries.
     */
    fun toYtDlpCliFlags(config: MediaExtrasConfig): List<String> = buildList {
        val effectiveMode = config.effectiveSubtitleMode
        if (config.subtitlesEnabled && effectiveMode != SubtitleMode.NONE) {
            add("--write-subs")
            add("--write-auto-subs")
            add("--sub-langs")
            add(config.normalizedLanguage)
            when (effectiveMode) {
                SubtitleMode.EMBED -> add("--embed-subs")
                SubtitleMode.SRT -> {
                    add("--sub-format")
                    add("srt")
                    add("--convert-subs")
                    add("srt")
                }
                SubtitleMode.VTT -> {
                    add("--sub-format")
                    add("vtt")
                    add("--convert-subs")
                    add("vtt")
                }
                SubtitleMode.NONE -> Unit
            }
        }
        if (config.embedChapters) {
            add("--embed-chapters")
        }
        val orderedCats = SponsorBlockCategory.entries
            .filter { it in config.sponsorBlockCategories }
            .map { it.wireValue }
        if (orderedCats.isNotEmpty()) {
            add("--sponsorblock-remove")
            add(orderedCats.joinToString(","))
        }
    }
}
