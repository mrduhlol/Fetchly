package com.fetchly.app.domain.vault

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.net.URLDecoder

private val Context.customFolderData by preferencesDataStore(name = "fetchly_custom_folders")

/** Persisted Storage Access Framework (SAF) custom download folder preference. */
interface CustomFolderPreferences {
    val customFolderUri: Flow<String?>
    val customFolderLabel: Flow<String?>
    suspend fun setCustomFolder(uriString: String, displayLabel: String = formatSafFolderLabel(uriString))
    suspend fun clearCustomFolder()
}

/** DataStore-backed SAF custom download folder store. */
class CustomFolderStore(context: Context) : CustomFolderPreferences {
    private val appContext = context.applicationContext

    override val customFolderUri: Flow<String?> = appContext.customFolderData.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[KEY_FOLDER_URI] }

    override val customFolderLabel: Flow<String?> = appContext.customFolderData.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[KEY_FOLDER_LABEL] ?: prefs[KEY_FOLDER_URI]?.let(::formatSafFolderLabel) }

    override suspend fun setCustomFolder(uriString: String, displayLabel: String) {
        appContext.customFolderData.edit { prefs ->
            prefs[KEY_FOLDER_URI] = uriString
            prefs[KEY_FOLDER_LABEL] = displayLabel.ifBlank { formatSafFolderLabel(uriString) }
        }
    }

    override suspend fun clearCustomFolder() {
        appContext.customFolderData.edit { prefs ->
            prefs.remove(KEY_FOLDER_URI)
            prefs.remove(KEY_FOLDER_LABEL)
        }
    }

    private companion object {
        val KEY_FOLDER_URI = stringPreferencesKey("saf_custom_folder_uri")
        val KEY_FOLDER_LABEL = stringPreferencesKey("saf_custom_folder_label")
    }
}

/** In-memory SAF custom folder store for unit tests and Compose previews. */
class InMemoryCustomFolderStore(
    initialUri: String? = null,
    initialLabel: String? = initialUri?.let(::formatSafFolderLabel),
) : CustomFolderPreferences {
    private val _uri = MutableStateFlow(initialUri)
    private val _label = MutableStateFlow(initialLabel)

    override val customFolderUri: Flow<String?> = _uri.asStateFlow()
    override val customFolderLabel: Flow<String?> = _label.asStateFlow()

    override suspend fun setCustomFolder(uriString: String, displayLabel: String) {
        _uri.value = uriString
        _label.value = displayLabel.ifBlank { formatSafFolderLabel(uriString) }
    }

    override suspend fun clearCustomFolder() {
        _uri.value = null
        _label.value = null
    }
}

/**
 * Formats a persisted SAF tree URI string into a readable folder path label.
 * Example: `content://com.android.externalstorage.documents/tree/primary%3ADownload%2FFetchly`
 * -> `Download/Fetchly`
 */
fun formatSafFolderLabel(uriString: String?): String {
    if (uriString.isNullOrBlank()) return DEFAULT_FOLDER_LABEL
    val decoded = runCatching { URLDecoder.decode(uriString, "UTF-8") }.getOrDefault(uriString)
    val treeSegment = decoded.substringAfter("/tree/", missingDelimiterValue = decoded)
    val cleaned = treeSegment
        .substringAfter("primary:", missingDelimiterValue = treeSegment)
        .trim('/')
    return cleaned.ifBlank { DEFAULT_FOLDER_LABEL }
}

const val DEFAULT_FOLDER_LABEL = "Downloads/Fetchly"
