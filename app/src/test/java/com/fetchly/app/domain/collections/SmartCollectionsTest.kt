package com.fetchly.app.domain.collections

import com.fetchly.app.domain.collections.SmartCollection.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartCollectionsTest {
    private val clock = Clock.fixed(Instant.parse("2026-01-01T19:00:00Z"), ZoneId.of("Asia/Kolkata"))
    private val engine = SmartCollectionsEngine(clock)
    private val item = CollectionItem("1", "Sunset", "YouTube", "VIDEO", 1024, "720p", 0)

    @Test fun overlappingGroupsPreserveOrderAndIncludeEmptyGroups() {
        val reel = item.copy(platform = "TikTok", qualityLabel = "4K", sizeBytes = Long.MAX_VALUE,
            createdAtMillis = clock.millis())
        val other = item.copy(id = "2", title = "Weekend #Shorts")
        val groups = engine.groupByCollection(listOf(reel, other))
        assertEquals(SmartCollection.entries.toSet(), groups.keys)
        assertEquals(listOf(reel, other), groups[SHORTS_AND_REELS])
        assertEquals(setOf(SHORTS_AND_REELS, ULTRA_HD_CINEMA, LARGE_FILES, TODAY_FETCHES),
            engine.collectionsFor(reel))
        assertTrue(groups.getValue(MUSIC_AND_AUDIO).isEmpty())
    }

    @Test fun mediaTypesPreventFalseVideoMatches() {
        val clip = item.copy(title = "Reels", qualityLabel = "2160p")
        assertEquals(setOf(MUSIC_AND_AUDIO), engine.collectionsFor(clip.copy(mediaType = "audio/mpeg")))
        assertEquals(setOf(SOCIAL_GALLERIES), engine.collectionsFor(clip.copy(mediaType = "IMAGE")))
        assertEquals(emptySet<SmartCollection>(), engine.collectionsFor(item.copy(title = "Shortcut")))
        assertEquals(setOf(SHORTS_AND_REELS), engine.collectionsFor(item.copy(tags = setOf("Reel"))))
    }

    @Test fun resolutionLabels() {
        for (quality in listOf("4k HDR", "2160p60", "1440P", "3840x2160", "2560x1440")) {
            assertTrue(quality, ULTRA_HD_CINEMA in engine.collectionsFor(item.copy(qualityLabel = quality)))
        }
        for (quality in listOf("", "1080p", "14400", "24K", "1440x1080", "1440x900", "2160x1080")) {
            assertTrue(quality, ULTRA_HD_CINEMA !in engine.collectionsFor(item.copy(qualityLabel = quality)))
        }
    }

    @Test fun sizeThresholdIsExclusive() {
        val limit = 100L * 1024 * 1024
        assertTrue(LARGE_FILES !in engine.collectionsFor(item.copy(sizeBytes = limit)))
        assertTrue(LARGE_FILES in engine.collectionsFor(item.copy(sizeBytes = limit + 1)))
    }

    @Test fun localDayIncludesOnlyTheCurrentCalendarDate() {
        val midnight = Instant.parse("2026-01-01T18:30:00Z").toEpochMilli()
        fun today(offset: Long) = TODAY_FETCHES in engine.collectionsFor(item.copy(createdAtMillis = midnight + offset))
        assertTrue(!today(-1))
        assertTrue(today(0))
        assertTrue(today(86_399_999))
        assertTrue(!today(86_400_000))
    }

    @Test fun tagsAreNormalizedAndDeduplicated() {
        val audio = item.copy(mediaType = "Audio", qualityLabel = " FLAC ", tags = setOf(" Jazz ", "JAZZ", ""))
        assertEquals(setOf("jazz", "youtube", "audio", "flac", "music and audio"), engine.generateTags(audio))
    }

    @Test fun ranksExactThenLeadingThenTokenThenSubstringThenSubsequence() {
        val titles = listOf("Sun", "Sunday", "My-Sun", "Asunder", "Slow unwind")
        val results = engine.fuzzySearch(titles.reversed().map { item.copy(title = it) }, "sUN")
        assertEquals(titles, results.map { it.item.title })
        assertTrue(results.zipWithNext().all { (a, b) -> a.score > b.score })
        assertEquals(listOf(0..0, 5..6), results.last().highlights)
    }

    @Test fun mixedTermsMergeHighlightsAndRequireEveryTerm() {
        val candidate = item.copy(title = "🎥 Night Sky", tags = setOf("Nature"))
        val result = engine.fuzzySearch(listOf(candidate), "sky  nig NIGHT nat you").single()
        assertEquals(listOf(3..7, 9..11), result.highlights)
        assertTrue(engine.fuzzySearch(listOf(candidate), "sky xyz").isEmpty())
    }

    @Test fun metadataMatchesDoNotHighlightUnrelatedTitleText() {
        val candidate = item.copy(qualityLabel = "4K")
        assertTrue(engine.fuzzySearch(listOf(candidate), "ultra 4k").single().highlights.isEmpty())
    }

    @Test fun blankQueriesAndTiesKeepInputOrder() {
        val items = listOf(item, item.copy(id = "2"))
        for (query in listOf("  \t", "sun")) {
            assertEquals(items, engine.fuzzySearch(items, query).map { it.item })
        }
        assertTrue(engine.fuzzySearch(emptyList(), "sun").isEmpty())
    }

    @Test fun fuzzySearchMatchesUnicodeCodePointsWithoutCrossSurrogateFalsePositives() {
        // 🎥 is \uD83C\uDFA5 and 🮬 is \uD83E\uDFAC; their outer halves (\uD83C + \uDFAC) form 🎬!
        val candidate = item.copy(title = "\uD83C\uDFA5 \uD83E\uDFAC")
        assertTrue(engine.fuzzySearch(listOf(candidate), "\uD83C\uDFAC").isEmpty())

        val actualEmojiMatch = engine.fuzzySearch(listOf(candidate), "\uD83C\uDFA5").single()
        assertEquals(listOf(0..1), actualEmojiMatch.highlights)
    }
}
