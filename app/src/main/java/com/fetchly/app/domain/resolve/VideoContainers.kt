package com.fetchly.app.domain.resolve

import com.fetchly.app.domain.model.MediaInfo
import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.QualityOption
import java.util.Locale

/** Both choices refer to actual source streams; the worker remuxes the selected output. */
object VideoContainers {
    private data class GroupKey(
        val label: String,
        val silentVideo: Boolean,
        val languages: Set<String>,
    )

    fun apply(media: MediaInfo): MediaInfo {
        val video = media.options.filter { it.kind == QualityKind.VIDEO }
        if (video.isEmpty()) return media

        val grouped = video.groupBy { option ->
            GroupKey(
                label = option.label,
                silentVideo = option.silentVideo,
                languages = option.normalizedLanguages(),
            )
        }

        val orderedGroups = grouped.entries
            .groupBy { it.key.label }
            .values
            .flatMap { sameLabel -> sameLabel.sortedBy { it.key.silentVideo } }

        val usedIds = video.mapTo(mutableSetOf()) { it.id }
        val outputs = orderedGroups.flatMap { (_, rawChoices) ->
            val choices = rawChoices.sortedByDescending { it.hasConfirmedAudio() }
            listOf("mp4", "mkv").map { container ->
                choices.firstOrNull { it.container.equals(container, ignoreCase = true) }
                    ?: choices.first().let { source ->
                        val remuxId = uniqueRemuxId(source.id, container, usedIds)
                        usedIds += remuxId
                        source.copy(
                            id = remuxId,
                            container = container,
                            needsMerge = true,
                        )
                    }
            }
        }
        return media.copy(options = outputs + media.options.filter { it.kind != QualityKind.VIDEO })
    }

    private fun QualityOption.normalizedLanguages(): Set<String> =
        streams.mapNotNullTo(linkedSetOf()) { stream ->
            stream.language?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
        }

    private fun QualityOption.hasConfirmedAudio(): Boolean =
        streams.any {
            !it.acodec.equals("none", ignoreCase = true) &&
                !it.acodec.equals("unknown", ignoreCase = true)
        }

    private fun uniqueRemuxId(baseId: String, container: String, usedIds: Set<String>): String {
        val preferred = "$baseId-as-$container"
        if (preferred !in usedIds) return preferred
        var index = 2
        while ("$preferred-$index" in usedIds) index++
        return "$preferred-$index"
    }
}
