package com.fetchly.app.domain.collections

import java.time.Clock
import java.time.Instant

data class CollectionItem(
    val id: String,
    val title: String,
    val platform: String,
    val mediaType: String,
    val sizeBytes: Long,
    val qualityLabel: String,
    val createdAtMillis: Long,
    val tags: Set<String> = emptySet(),
)

enum class SmartCollection(val tag: String) {
    MUSIC_AND_AUDIO("music and audio"),
    SHORTS_AND_REELS("shorts and reels"),
    ULTRA_HD_CINEMA("ultra hd cinema"),
    SOCIAL_GALLERIES("social galleries"),
    LARGE_FILES("large files"),
    TODAY_FETCHES("today"),
}

data class SearchResult(
    val item: CollectionItem,
    val score: Int,
    /** Sorted, inclusive UTF-16 ranges in the original title. Metadata matches have no ranges. */
    val highlights: List<IntRange>,
)

class SmartCollectionsEngine(private val clock: Clock = Clock.systemDefaultZone()) {
    private val shortForm = Regex("""\b(shorts?|reels?|tiktok)\b""", RegexOption.IGNORE_CASE)
    private val dimensions = Regex("""(?<!\d)(\d{2,5})\s*[x×]\s*(\d{2,5})(?!\d)""", RegexOption.IGNORE_CASE)
    private val highResolution = Regex(
        """(?<![a-z\d])(?:[48]k|(?:1440|2160|4320)(?:[ip]\d*)?)(?![a-z\d])""",
        RegexOption.IGNORE_CASE,
    )

    private fun today() = Instant.now(clock).atZone(clock.zone).toLocalDate()

    fun collectionsFor(item: CollectionItem): Set<SmartCollection> = collectionsFor(item, today())

    private fun collectionsFor(item: CollectionItem, date: java.time.LocalDate) = buildSet {
        val type = item.mediaType.trim().substringBefore('/').lowercase()
        if (type == "audio" || type == "music") add(SmartCollection.MUSIC_AND_AUDIO)
        if (type == "video") {
            if (shortForm.containsMatchIn(item.platform) || shortForm.containsMatchIn(item.title) ||
                item.tags.any(shortForm::containsMatchIn)
            ) add(SmartCollection.SHORTS_AND_REELS)
            if (isUltraHd(item.qualityLabel)) add(SmartCollection.ULTRA_HD_CINEMA)
        }
        if (type in imageTypes) add(SmartCollection.SOCIAL_GALLERIES)
        if (item.sizeBytes > 100L * 1024 * 1024) add(SmartCollection.LARGE_FILES)
        if (Instant.ofEpochMilli(item.createdAtMillis).atZone(clock.zone).toLocalDate() == date) {
            add(SmartCollection.TODAY_FETCHES)
        }
    }

    private fun isUltraHd(qualityLabel: String): Boolean {
        if (dimensions.findAll(qualityLabel).any { match ->
                (match.groupValues[2].toIntOrNull() ?: 0) >= 1440
            }
        ) {
            return true
        }
        val withoutDimensions = dimensions.replace(qualityLabel, " ")
        return highResolution.containsMatchIn(withoutDimensions)
    }

    /** Includes empty collections and preserves input order within each collection. */
    fun groupByCollection(items: Iterable<CollectionItem>): Map<SmartCollection, List<CollectionItem>> {
        val date = today()
        val groups = SmartCollection.entries.associateWith { mutableListOf<CollectionItem>() }
        for (item in items) {
            for (collection in collectionsFor(item, date)) groups.getValue(collection).add(item)
        }
        return groups
    }

    fun generateTags(item: CollectionItem): Set<String> = generateTags(item, today())

    private fun generateTags(item: CollectionItem, date: java.time.LocalDate) = buildSet {
        fun include(value: String) {
            val tag = value.trim().lowercase()
            if (tag.isNotEmpty()) add(tag)
        }
        item.tags.forEach(::include)
        include(item.platform)
        include(item.mediaType)
        include(item.qualityLabel)
        collectionsFor(item, date).forEach { add(it.tag) }
    }

    /** All terms must match, in any order. Equal scores retain input order. */
    fun fuzzySearch(items: Iterable<CollectionItem>, query: String): List<SearchResult> {
        val trimmedQuery = query.trim()
        val terms = trimmedQuery.split(whitespace)
            .filter(String::isNotEmpty)
            .map(::CodePointText)
            .distinctBy { it.folded.toList() }
        if (terms.isEmpty()) return items.map { SearchResult(it, 0, emptyList()) }
        val queryPoints = CodePointText(trimmedQuery)
        val date = today()
        return items.mapNotNull { item ->
            val titlePoints = CodePointText(item.title)
            var tags: List<CodePointText>? = null
            var score = 0
            val positions = sortedSetOf<Int>()
            for (term in terms) {
                val match = matchTitle(titlePoints, term)
                if (match != null) {
                    score += match.score
                    match.positions.forEach { positions.add(it) }
                } else {
                    val metadata = tags ?: generateTags(item, date).map(::CodePointText).also { tags = it }
                    if (metadata.none { prefixCpIndex(it, term) >= 0 }) return@mapNotNull null
                    score += 20
                }
            }
            if (titlePoints.equalsFolded(queryPoints)) score += 100
            val ranges = mutableListOf<IntRange>()
            for (index in positions) {
                val previous = ranges.lastOrNull()
                if (previous != null && previous.last + 1 == index) {
                    ranges[ranges.lastIndex] = previous.first..index
                } else ranges.add(index..index)
            }
            SearchResult(item, score, ranges)
        }.sortedByDescending { it.score }
    }

    private data class Match(val score: Int, val positions: IntArray)

    private class CodePointText(text: String) {
        val codePoints: IntArray
        val folded: IntArray
        val utf16Starts: IntArray
        val utf16Lengths: IntArray
        val size: Int

        init {
            val count = text.codePointCount(0, text.length)
            codePoints = IntArray(count)
            folded = IntArray(count)
            utf16Starts = IntArray(count)
            utf16Lengths = IntArray(count)
            var offset = 0
            var idx = 0
            while (offset < text.length) {
                val cp = text.codePointAt(offset)
                val charLen = Character.charCount(cp)
                codePoints[idx] = cp
                folded[idx] = foldCodePoint(cp)
                utf16Starts[idx] = offset
                utf16Lengths[idx] = charLen
                offset += charLen
                idx++
            }
            size = idx
        }

        fun equalsFolded(other: CodePointText): Boolean =
            folded.contentEquals(other.folded)

        fun utf16PositionsForContiguous(startCp: Int, countCp: Int): IntArray {
            if (countCp <= 0) return IntArray(0)
            val firstUtf16 = utf16Starts[startCp]
            val lastCp = startCp + countCp - 1
            val endUtf16Exclusive = utf16Starts[lastCp] + utf16Lengths[lastCp]
            return IntArray(endUtf16Exclusive - firstUtf16) { firstUtf16 + it }
        }

        fun utf16PositionsForIndices(cpIndices: IntArray): IntArray {
            var totalChars = 0
            for (cpIndex in cpIndices) {
                totalChars += utf16Lengths[cpIndex]
            }
            val out = IntArray(totalChars)
            var pos = 0
            for (cpIndex in cpIndices) {
                val start = utf16Starts[cpIndex]
                val len = utf16Lengths[cpIndex]
                for (d in 0 until len) {
                    out[pos++] = start + d
                }
            }
            return out
        }

        private fun foldCodePoint(cp: Int): Int {
            if (cp in 0xD800..0xDFFF) return cp
            return Character.toLowerCase(Character.toUpperCase(cp))
        }
    }

    private fun prefixCpIndex(text: CodePointText, term: CodePointText): Int {
        if (term.size == 0 || term.size > text.size) return -1
        for (i in 0..(text.size - term.size)) {
            if ((i == 0 || !Character.isLetterOrDigit(text.codePoints[i - 1])) &&
                matchesAt(text, i, term)
            ) {
                return i
            }
        }
        return -1
    }

    private fun indexOfCp(text: CodePointText, term: CodePointText): Int {
        if (term.size == 0 || term.size > text.size) return -1
        for (i in 0..(text.size - term.size)) {
            if (matchesAt(text, i, term)) return i
        }
        return -1
    }

    private fun matchesAt(text: CodePointText, offset: Int, term: CodePointText): Boolean {
        for (k in 0 until term.size) {
            if (text.folded[offset + k] != term.folded[k]) return false
        }
        return true
    }

    private fun matchTitle(title: CodePointText, term: CodePointText): Match? {
        if (term.size > title.size) return null
        val prefix = prefixCpIndex(title, term)
        val start = if (prefix >= 0) prefix else indexOfCp(title, term)
        if (start >= 0) {
            val score = when {
                start == 0 -> 100
                prefix >= 0 -> 85
                else -> 65
            }
            return Match(score, title.utf16PositionsForContiguous(start, term.size))
        }
        val cpIndices = IntArray(term.size)
        var next = 0
        for (i in 0 until term.size) {
            var found = -1
            val target = term.folded[i]
            for (j in next until title.size) {
                if (title.folded[j] == target) {
                    found = j
                    break
                }
            }
            if (found < 0) return null
            cpIndices[i] = found
            next = found + 1
        }
        val gaps = next - cpIndices.first() - term.size
        return Match(50 - gaps.coerceAtMost(25), title.utf16PositionsForIndices(cpIndices))
    }

    private companion object {
        val imageTypes = setOf("image", "photo", "gallery", "carousel")
        val whitespace = Regex("""\s+""")
    }
}
