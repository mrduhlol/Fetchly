package com.fetchly.app.domain.playlist

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object PlaylistParser {

    sealed interface ParseResult {
        data class Success(val summary: PlaylistSummary) : ParseResult
        data class Error(val message: String) : ParseResult
    }

    fun parse(jsonString: String): ParseResult {
        if (jsonString.isBlank()) {
            return ParseResult.Error("Empty playlist response.")
        }
        val root = try {
            JSONObject(jsonString)
        } catch (e: JSONException) {
            return ParseResult.Error("Malformed playlist response.")
        }

        if (!root.optBoolean("ok", false)) {
            val error = root.optString("error").trim().ifEmpty { "Failed to resolve playlist." }
            return ParseResult.Error(error)
        }

        val entriesArray = root.optJSONArray("entries") ?: JSONArray()
        val entries = buildList(entriesArray.length()) {
            for (i in 0 until entriesArray.length()) {
                val item = entriesArray.optJSONObject(i) ?: continue
                val url = item.optString("url").trim()
                if (url.isEmpty()) continue
                val id = item.optString("id").trim().ifEmpty { url }
                val title = item.optString("title").trim().ifEmpty { "Untitled" }
                val durationSeconds = item.optInt("durationSeconds", 0).coerceAtLeast(0)
                val uploader = item.optString("uploader").trim()
                val thumbnailUrl = item.optString("thumbnailUrl").trim()
                add(
                    PlaylistEntry(
                        id = id,
                        title = title,
                        url = url,
                        durationSeconds = durationSeconds,
                        uploader = uploader,
                        thumbnailUrl = thumbnailUrl,
                    ),
                )
            }
        }

        if (entries.isEmpty()) {
            return ParseResult.Error("Playlist contains no downloadable items.")
        }

        val summary = PlaylistSummary(
            title = root.optString("title").trim().ifEmpty { "Untitled Playlist" },
            uploader = root.optString("uploader").trim(),
            sourceUrl = root.optString("url").trim(),
            entries = entries,
            truncated = root.optBoolean("truncated", false),
        )
        return ParseResult.Success(summary)
    }
}
