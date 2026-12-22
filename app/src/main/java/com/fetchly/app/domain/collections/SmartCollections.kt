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
    private val highResolution = Regex("""(?<!\d)(4k|2160|1440)(?!\d)""", RegexOption.IGNORE_CASE)

    private fun today() = Instant.now(clock).atZone(clock.zone).toLocalDate()

    fun collectionsFor(item: CollectionItem): Set<SmartCollection> = collectionsFor(item, today())

    private fun collectionsFor(item: CollectionItem, date: java.time.LocalDate) = buildSet {
        val type = item.mediaType.trim().substringBefore('/').lowercase()
        if (type == "audio" || type == "music") add(SmartCollection.MUSIC_AND_AUDIO)
        if (type == "video") {
            if (shortForm.containsMatchIn(item.platform) || shortForm.containsMatchIn(item.title) ||
                item.tags.any(shortForm::containsMatchIn)
            ) add(SmartCollection.SHORTS_AND_REELS)
            if (highResolution.containsMatchIn(item.qualityLabel)) add(SmartCollection.ULTRA_HD_CINEMA)
        }
        if (type in imageTypes) add(SmartCollection.SOCIAL_GALLERIES)
        if (item.sizeBytes > 100L * 1024 * 1024) add(SmartCollection.LARGE_FILES)
        if (Instant.ofEpochMilli(item.createdAtMillis).atZone(clock.zone).toLocalDate() == date) {
            add(SmartCollection.TODAY_FETCHES)
        }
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
        val terms = query.trim().split(whitespace).filter(String::isNotEmpty).distinctBy { it.lowercase() }
        if (terms.isEmpty()) return items.map { SearchResult(it, 0, emptyList()) }
        val date = today()
        return items.mapNotNull { item ->
            var tags: Set<String>? = null
            var score = 0
            val positions = sortedSetOf<Int>()
            for (term in terms) {
                val match = matchTitle(item.title, term)
                if (match != null) {
                    score += match.score
                    match.positions.forEach { positions.add(it) }
                } else {
                    val metadata = tags ?: generateTags(item, date).also { tags = it }
                    if (metadata.none { prefixIndex(it, term) >= 0 }) return@mapNotNull null
                    score += 20
                }
            }
            if (item.title.equals(query.trim(), ignoreCase = true)) score += 100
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

    private fun prefixIndex(text: String, term: String): Int {
        for (i in 0..(text.length - term.length)) {
            if ((i == 0 || !text[i - 1].isLetterOrDigit()) && text.startsWith(term, i, true)) return i
        }
        return -1
    }

    private fun matchTitle(title: String, term: String): Match? {
        if (term.length > title.length) return null
        val prefix = prefixIndex(title, term)
        val start = if (prefix >= 0) prefix else title.indexOf(term, ignoreCase = true)
        if (start >= 0) {
            val score = when {
                start == 0 -> 100
                prefix >= 0 -> 85
                else -> 65
            }
            return Match(score, IntArray(term.length) { start + it })
        }
        val indices = IntArray(term.length)
        var next = 0
        for (i in term.indices) {
            val index = title.indexOf(term[i], next, ignoreCase = true)
            if (index < 0) return null
            indices[i] = index
            next = index + 1
        }
        val gaps = next - indices.first() - term.length
        return Match(50 - gaps.coerceAtMost(25), indices)
    }

    private companion object {
        val imageTypes = setOf("image", "photo", "gallery", "carousel")
        val whitespace = Regex("""\s+""")
    }
}
