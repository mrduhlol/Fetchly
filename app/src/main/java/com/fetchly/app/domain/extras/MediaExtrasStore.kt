package com.fetchly.app.domain.extras

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

// Top-level so every MediaExtrasStore instance shares one DataStore.
private val Context.mediaExtrasData by preferencesDataStore(name = "fetchly_media_extras")

/**
 * Persists default Subtitles, Chapters, and SponsorBlock preferences using DataStore.
 */
class MediaExtrasStore(context: Context) {

    private val context = context.applicationContext

    val config: Flow<MediaExtrasConfig> = context.mediaExtrasData.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val mode = SubtitleMode.fromWire(prefs[KEY_SUBTITLE_MODE])
            val categories = (prefs[KEY_SPONSORBLOCK_CATEGORIES] ?: emptySet())
                .mapNotNull { SponsorBlockCategory.fromWire(it) }
                .toSet()
            MediaExtrasConfig(
                subtitlesEnabled = prefs[KEY_SUBTITLES_ENABLED] ?: false,
                subtitleLanguage = MediaExtrasConfig.sanitizeLanguageCode(prefs[KEY_SUBTITLE_LANG]),
                subtitleMode = if (mode == SubtitleMode.NONE) SubtitleMode.EMBED else mode,
                embedChapters = prefs[KEY_EMBED_CHAPTERS] ?: false,
                sponsorBlockCategories = categories,
            )
        }

    suspend fun update(config: MediaExtrasConfig) {
        context.mediaExtrasData.edit { prefs ->
            prefs[KEY_SUBTITLES_ENABLED] = config.subtitlesEnabled
            prefs[KEY_SUBTITLE_LANG] = config.normalizedLanguage
            prefs[KEY_SUBTITLE_MODE] = config.subtitleMode.wireValue
            prefs[KEY_EMBED_CHAPTERS] = config.embedChapters
            prefs[KEY_SPONSORBLOCK_CATEGORIES] = config.sponsorBlockCategories
                .map { it.wireValue }
                .toSet()
        }
    }

    suspend fun setSubtitlesEnabled(enabled: Boolean) {
        context.mediaExtrasData.edit { prefs ->
            prefs[KEY_SUBTITLES_ENABLED] = enabled
        }
    }

    suspend fun setSubtitleLanguage(language: String) {
        context.mediaExtrasData.edit { prefs ->
            prefs[KEY_SUBTITLE_LANG] = MediaExtrasConfig.sanitizeLanguageCode(language)
        }
    }

    suspend fun setSubtitleMode(mode: SubtitleMode) {
        context.mediaExtrasData.edit { prefs ->
            prefs[KEY_SUBTITLE_MODE] = mode.wireValue
        }
    }

    suspend fun setEmbedChapters(enabled: Boolean) {
        context.mediaExtrasData.edit { prefs ->
            prefs[KEY_EMBED_CHAPTERS] = enabled
        }
    }

    suspend fun toggleSponsorBlockCategory(category: SponsorBlockCategory) {
        context.mediaExtrasData.edit { prefs ->
            val current = prefs[KEY_SPONSORBLOCK_CATEGORIES]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(category.wireValue)) {
                current.remove(category.wireValue)
            }
            prefs[KEY_SPONSORBLOCK_CATEGORIES] = current
        }
    }

    suspend fun reset() {
        update(MediaExtrasConfig.DEFAULT)
    }

    private companion object {
        val KEY_SUBTITLES_ENABLED = booleanPreferencesKey("subtitles_enabled")
        val KEY_SUBTITLE_LANG = stringPreferencesKey("subtitle_lang")
        val KEY_SUBTITLE_MODE = stringPreferencesKey("subtitle_mode")
        val KEY_EMBED_CHAPTERS = booleanPreferencesKey("embed_chapters")
        val KEY_SPONSORBLOCK_CATEGORIES = stringSetPreferencesKey("sponsorblock_categories")
    }
}
