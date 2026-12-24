package com.fetchly.app.domain.quickfetch

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

interface QuickFetchStorage {
    fun getString(key: String, default: String? = null): String?
    fun putString(key: String, value: String)
}

class SharedPreferencesQuickFetchStorage(
    private val prefs: SharedPreferences,
) : QuickFetchStorage {
    override fun getString(key: String, default: String?): String? = prefs.getString(key, default)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
}

object QuickFetchPresetCodec {
    fun encode(presets: List<QuickFetchPreset>): String {
        val array = JSONArray()
        for (preset in presets) {
            val obj = JSONObject()
            obj.put("id", preset.id)
            obj.put("label", preset.label)
            obj.put("shortLabel", preset.shortLabel)
            obj.put("mode", preset.mode.name)
            obj.put("container", preset.container)
            if (preset.maxHeight != null) obj.put("maxHeight", preset.maxHeight)
            if (preset.audioBitrateKbps != null) obj.put("audioBitrateKbps", preset.audioBitrateKbps)
            obj.put("embedCoverArt", preset.embedCoverArt)
            obj.put("isBuiltIn", preset.isBuiltIn)
            array.put(obj)
        }
        return array.toString()
    }

    fun decode(json: String?): List<QuickFetchPreset> {
        if (json.isNullOrBlank()) return DefaultQuickFetchPresets.all
        return runCatching {
            val array = JSONArray(json)
            val result = mutableListOf<QuickFetchPreset>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val label = obj.optString("label").trim()
                val shortLabel = obj.optString("shortLabel").trim().ifEmpty { label }
                val container = obj.optString("container").trim().lowercase()
                val mode = runCatching {
                    QuickFetchMediaMode.valueOf(obj.optString("mode"))
                }.getOrNull() ?: continue
                if (id.isEmpty() || label.isEmpty() || container.isEmpty()) continue
                result += QuickFetchPreset(
                    id = id,
                    label = label,
                    shortLabel = shortLabel,
                    mode = mode,
                    container = container,
                    maxHeight = if (obj.has("maxHeight") && !obj.isNull("maxHeight")) obj.optInt("maxHeight") else null,
                    audioBitrateKbps = if (obj.has("audioBitrateKbps") && !obj.isNull("audioBitrateKbps")) {
                        obj.optInt("audioBitrateKbps")
                    } else {
                        null
                    },
                    embedCoverArt = obj.optBoolean("embedCoverArt", false),
                    isBuiltIn = obj.optBoolean("isBuiltIn", false),
                )
            }
            result.ifEmpty { DefaultQuickFetchPresets.all }
        }.getOrDefault(DefaultQuickFetchPresets.all)
    }
}

class QuickFetchPresetStore(
    private val storage: QuickFetchStorage,
) {
    fun getPresets(): List<QuickFetchPreset> {
        val raw = storage.getString(KEY_PRESETS_JSON)
        return QuickFetchPresetCodec.decode(raw)
    }

    fun getSelectedPresetId(): String {
        val presets = getPresets()
        val storedId = storage.getString(KEY_SELECTED_PRESET_ID)
        return if (storedId != null && presets.any { it.id == storedId }) {
            storedId
        } else {
            presets.first().id
        }
    }

    fun getSelectedPreset(): QuickFetchPreset {
        val presets = getPresets()
        val selectedId = getSelectedPresetId()
        return presets.firstOrNull { it.id == selectedId } ?: presets.first()
    }

    fun selectPreset(id: String): QuickFetchPreset? {
        val preset = getPresets().firstOrNull { it.id == id } ?: return null
        storage.putString(KEY_SELECTED_PRESET_ID, preset.id)
        return preset
    }

    fun upsertPreset(preset: QuickFetchPreset): List<QuickFetchPreset> {
        val current = getPresets().toMutableList()
        val index = current.indexOfFirst { it.id == preset.id }
        if (index >= 0) {
            current[index] = preset
        } else {
            current += preset
        }
        persist(current)
        return current
    }

    fun removePreset(id: String): List<QuickFetchPreset> {
        val current = getPresets()
        if (current.size <= 1) return current
        val updated = current.filterNot { it.id == id }
        val finalPresets = updated.ifEmpty { DefaultQuickFetchPresets.all }
        persist(finalPresets)
        if (storage.getString(KEY_SELECTED_PRESET_ID) == id) {
            storage.putString(KEY_SELECTED_PRESET_ID, finalPresets.first().id)
        }
        return finalPresets
    }

    fun resetDefaults(): List<QuickFetchPreset> {
        val defaults = DefaultQuickFetchPresets.all
        persist(defaults)
        storage.putString(KEY_SELECTED_PRESET_ID, defaults.first().id)
        return defaults
    }

    private fun persist(presets: List<QuickFetchPreset>) {
        storage.putString(KEY_PRESETS_JSON, QuickFetchPresetCodec.encode(presets))
    }

    companion object {
        private const val PREFS_NAME = "fetchly_quick_fetch_presets"
        private const val KEY_PRESETS_JSON = "presets_json"
        private const val KEY_SELECTED_PRESET_ID = "selected_preset_id"

        fun fromContext(context: Context): QuickFetchPresetStore {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return QuickFetchPresetStore(SharedPreferencesQuickFetchStorage(prefs))
        }
    }
}
