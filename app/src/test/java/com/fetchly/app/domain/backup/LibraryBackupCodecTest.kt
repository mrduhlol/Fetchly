package com.fetchly.app.domain.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryBackupCodecTest {

    @Test
    fun roundTripEncodeAndDecode_preservesFullPayload() {
        val original = BackupPayload(
            schemaVersion = 1,
            exportedAtMillis = 1734567890123L,
            entries = listOf(
                BackupEntry(
                    id = "entry-1",
                    url = "https://example.com/watch?v=abc123",
                    title = "Sample Video",
                    platform = "YouTube",
                    mediaType = "VIDEO",
                    sizeBytes = 52_428_800L,
                    createdAtMillis = 1734500000000L
                ),
                BackupEntry(
                    id = "entry-2",
                    url = "https://example.org/audio/track-9.mp3",
                    title = "Podcast Episode 9",
                    platform = "SoundCloud",
                    mediaType = "AUDIO",
                    sizeBytes = 8_388_608L,
                    createdAtMillis = 1734511111111L
                )
            ),
            savedTemplates = listOf(
                "{platform}/{title}.{ext}",
                "{date}_{id}"
            ),
            queuedUrls = listOf(
                "https://example.com/queued/1",
                "https://example.com/queued/2"
            )
        )

        val encoded = LibraryBackupCodec.encode(original)
        val decoded = LibraryBackupCodec.decode(encoded)

        assertTrue("Expected decode to succeed, got: ${decoded.exceptionOrNull()}", decoded.isSuccess)
        assertEquals(original, decoded.getOrThrow())
    }

    @Test
    fun roundTripEncodeAndDecode_emptyLists_succeeds() {
        val original = BackupPayload(
            exportedAtMillis = 0L,
            entries = emptyList(),
            savedTemplates = emptyList(),
            queuedUrls = emptyList()
        )

        val encoded = LibraryBackupCodec.encode(original)
        val decoded = LibraryBackupCodec.decode(encoded)

        assertTrue(decoded.isSuccess)
        assertEquals(original, decoded.getOrThrow())
    }

    @Test
    fun roundTripEncodeAndDecode_handlesSpecialCharactersQuotesAndNewlines() {
        val trickyTitle = "Line 1 \"quoted\"\nLine 2 \\backslash\\\r\n\tTabbed\u0007Bell — Unicode 日本語 🎬"
        val original = BackupPayload(
            exportedAtMillis = 1734567890999L,
            entries = listOf(
                BackupEntry(
                    id = "id-\"special\"\\1",
                    url = "https://example.com/path?a=1&b=\"2\"",
                    title = trickyTitle,
                    platform = "Custom\nPlatform",
                    mediaType = "VIDEO",
                    sizeBytes = 1024L,
                    createdAtMillis = 1734560000000L
                )
            ),
            savedTemplates = listOf("{title}\\\"{id}\"\n"),
            queuedUrls = listOf("https://example.com/q?x=1\t2")
        )

        val encoded = LibraryBackupCodec.encode(original)
        val decoded = LibraryBackupCodec.decode(encoded)

        assertTrue("Expected decode to succeed, got: ${decoded.exceptionOrNull()}", decoded.isSuccess)
        assertEquals(original, decoded.getOrThrow())
    }

    @Test
    fun decode_detectsTamperedPayloadData() {
        val original = BackupPayload(
            exportedAtMillis = 1734567890123L,
            entries = listOf(
                BackupEntry(
                    id = "entry-1",
                    url = "https://example.com/video",
                    title = "Original Title",
                    platform = "YouTube",
                    mediaType = "VIDEO",
                    sizeBytes = 1000L,
                    createdAtMillis = 1734500000000L
                )
            ),
            savedTemplates = listOf("{title}"),
            queuedUrls = emptyList()
        )

        val encoded = LibraryBackupCodec.encode(original)
        val tampered = encoded.replace("Original Title", "Tampered Title")

        val result = LibraryBackupCodec.decode(tampered)

        assertTrue("Expected checksum tamper detection failure", result.isFailure)
        assertTrue(
            result.exceptionOrNull()?.message?.contains("checksum", ignoreCase = true) == true
        )
    }

    @Test
    fun decode_detectsTamperedChecksum() {
        val original = BackupPayload(
            exportedAtMillis = 1734567890123L,
            entries = emptyList(),
            savedTemplates = emptyList(),
            queuedUrls = listOf("https://example.com/item")
        )

        val encoded = LibraryBackupCodec.encode(original)
        val tampered = encoded.replace(
            Regex("\"checksum\":\"[0-9a-f]{64}\""),
            "\"checksum\":\"0000000000000000000000000000000000000000000000000000000000000000\""
        )

        val result = LibraryBackupCodec.decode(tampered)

        assertTrue("Expected failure on mismatched checksum", result.isFailure)
    }

    @Test
    fun decode_rejectsUnsupportedSchemaVersion() {
        val futurePayload = BackupPayload(
            schemaVersion = 99,
            exportedAtMillis = 1734567890123L,
            entries = emptyList(),
            savedTemplates = emptyList(),
            queuedUrls = emptyList()
        )

        val encoded = LibraryBackupCodec.encode(futurePayload)
        val result = LibraryBackupCodec.decode(encoded)

        assertTrue("Expected unsupported schema version failure", result.isFailure)
        assertTrue(
            result.exceptionOrNull()?.message?.contains("schema version", ignoreCase = true) == true
        )
    }

    @Test
    fun decode_rejectsMalformedJson() {
        val result = LibraryBackupCodec.decode("{not valid json")
        assertTrue(result.isFailure)
    }
}
