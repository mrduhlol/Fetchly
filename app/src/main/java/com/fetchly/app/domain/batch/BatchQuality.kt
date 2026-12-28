package com.fetchly.app.domain.batch

import com.fetchly.app.domain.model.*

enum class BatchQuality(val label: String) {
    BEST("Best video with sound"), P1080("Video up to 1080p"), P720("Video up to 720p"), AUDIO("Audio only");

    fun choose(media: MediaInfo): QualityOption? {
        val options = media.options
        if (options.all { it.kind == QualityKind.FILE }) return options.firstOrNull()
        val candidates = if (this == AUDIO) options.filter { it.kind == QualityKind.AUDIO }
            else options.filter { it.kind == QualityKind.VIDEO && !it.silentVideo }

        val maxKnownStreamHeight = options.asSequence()
            .flatMap { it.streams.asSequence() }
            .mapNotNull { it.height?.takeIf { h -> h > 0 } }
            .maxOrNull()
        val reliableMediaHeight = media.height?.takeIf { h ->
            h > 0 && (maxKnownStreamHeight == null || maxKnownStreamHeight <= h)
        }

        fun effectiveHeight(option: QualityOption): Int? =
            option.streams.mapNotNull { it.height?.takeIf { h -> h > 0 } }.maxOrNull()
                ?: reliableMediaHeight

        val cap: Int? = when (this) {
            P1080 -> 1080
            P720 -> 720
            BEST, AUDIO -> null
        }
        val eligible = if (cap == null) {
            candidates
        } else {
            candidates.filter { option ->
                val height = effectiveHeight(option)
                height != null && height <= cap
            }
        }
        return eligible.sortedWith(
            compareByDescending<QualityOption> { if (this == AUDIO) 0 else (effectiveHeight(it) ?: 0) }
                .thenByDescending { option -> option.streams.any { (it.height ?: 0) > 0 } }
                .thenByDescending { it.streams.mapNotNull { s -> s.languagePreference }.maxOrNull() ?: 0 }
                .thenByDescending { it.streams.mapNotNull { s -> s.abr }.maxOrNull() ?: 0 }
        ).firstOrNull()
    }
}
