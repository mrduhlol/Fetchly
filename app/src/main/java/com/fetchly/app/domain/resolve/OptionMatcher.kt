package com.fetchly.app.domain.resolve

import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.QualityOption
import com.fetchly.app.domain.model.StreamRef
import java.util.Locale
import kotlin.math.abs

/**
 * Finds the freshly resolved option that corresponds to a stored stream
 * signature (used on retry, after re-resolving, when yt-dlp's format ids may
 * have changed).
 *
 * Primary key: the multiset of (height, vcodec, acodec, ext) across the
 * option's streams. Fallback: (height, videoPresence, audioPresence, ext) so
 * codec rotation still matches without ever downgrading audible media to silent.
 * No match → null, and the caller asks the user to pick again.
 */
object OptionMatcher {

    private enum class AudioTrackPresence { PRESENT, NONE, UNKNOWN }

    fun match(signature: List<StreamRef>, options: List<QualityOption>): QualityOption? {
        if (signature.isEmpty()) return null

        return options.firstOrNull { matches(signature, it, primary = true) }
            ?: options.firstOrNull { matches(signature, it, primary = false) }
    }

    private fun matches(signature: List<StreamRef>, option: QualityOption, primary: Boolean): Boolean {
        if (signature.size != option.streams.size) return false
        if (signature.hasAnyAudioTrack() != option.streams.hasAnyAudioTrack()) return false
        if (signature.hasAnyVideoTrack() != option.streams.hasAnyVideoTrack()) return false

        val remaining = option.streams.toMutableList()
        // Match explicit languages first; older rows without a language are wildcards.
        for (expected in signature.sortedByDescending { it.language != null }) {
            val index = remaining.indexOfFirst { fresh ->
                val sameShape = if (primary) expected.primaryKey() == fresh.primaryKey()
                    else expected.fallbackKey() == fresh.fallbackKey()
                val sameLanguage = expected.language == null || expected.language.equals(fresh.language, ignoreCase = true)
                val sameAudioQuality = option.kind != QualityKind.AUDIO || expected.abr == null ||
                    (fresh.abr != null && abs(expected.abr - fresh.abr) <= maxOf(1.0, expected.abr * 0.05))
                val expectedItem = expected.formatId.takeIf { it.startsWith("x-entry-") }?.substringBefore("::")
                val freshItem = fresh.formatId.takeIf { it.startsWith("x-entry-") }?.substringBefore("::")
                sameShape && sameLanguage && sameAudioQuality && expectedItem == freshItem
            }
            if (index < 0) return false
            remaining.removeAt(index)
        }
        return true
    }

    private fun StreamRef.primaryKey(): String =
        "$height|${vcodec.lowercase(Locale.ROOT)}|${acodec.lowercase(Locale.ROOT)}|${ext.lowercase(Locale.ROOT)}"

    private fun StreamRef.fallbackKey(): String =
        "$height|${hasVideoTrack()}|${audioTrackPresence()}|${ext.lowercase(Locale.ROOT)}"

    private fun StreamRef.hasVideoTrack(): Boolean =
        vcodec.isNotBlank() && !vcodec.equals("none", ignoreCase = true)

    private fun StreamRef.audioTrackPresence(): AudioTrackPresence = when {
        acodec.isBlank() || acodec.equals("none", ignoreCase = true) -> AudioTrackPresence.NONE
        acodec.equals("unknown", ignoreCase = true) -> AudioTrackPresence.UNKNOWN
        else -> AudioTrackPresence.PRESENT
    }

    private fun List<StreamRef>.hasAnyVideoTrack(): Boolean =
        any { it.hasVideoTrack() }

    private fun List<StreamRef>.hasAnyAudioTrack(): Boolean =
        any { it.audioTrackPresence() != AudioTrackPresence.NONE }
}
