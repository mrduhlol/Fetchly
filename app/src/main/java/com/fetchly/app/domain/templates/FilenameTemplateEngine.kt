package com.fetchly.app.domain.templates

import java.util.Locale

/**
 * Metadata values used to populate filename template tokens.
 */
data class FilenameMetadata(
    val title: String? = null,
    val creator: String? = null,
    val platform: String? = null,
    val quality: String? = null,
    val date: String? = null,
    val ext: String? = null,
    val duration: String? = null,
    val index: Int? = null
)

/**
 * Built-in filename template presets.
 */
enum class TemplatePreset(
    val displayName: String,
    val template: String
) {
    CLEAN("Clean", "{title}.{ext}"),
    CREATOR_FIRST("Creator First", "{creator} - {title}.{ext}"),
    ARCHIVE_ISO("Archive (ISO)", "{date}_{platform}_{creator}_{title}_{quality}.{ext}"),
    MUSIC_TRACK("Music Track", "{creator} - {title} ({duration}).{ext}"),
    BATCH_NUMBERED("Batch Numbered", "{index} - {title}.{ext}")
}

/**
 * Result of validating a filename template string.
 */
data class TemplateValidationResult(
    val isValid: Boolean,
    val unknownTokens: List<String> = emptyList(),
    val syntaxErrors: List<String> = emptyList()
)

/**
 * Pure Kotlin Smart Filename Template Engine for Fetchly.
 *
 * Supports token substitution, built-in presets, Android/FAT32/exFAT-safe
 * sanitization, collision resolution, and template validation.
 */
class FilenameTemplateEngine(
    private val defaultMaxChars: Int = DEFAULT_MAX_CHARS,
    private val defaultMaxBytes: Int = DEFAULT_MAX_BYTES
) {

    /**
     * Validates [template] for syntax issues (blank template, empty/nested/unbalanced braces)
     * and unknown token names.
     */
    fun validate(template: String): TemplateValidationResult {
        val syntaxErrors = mutableListOf<String>()
        val unknownTokens = linkedSetOf<String>()

        if (template.isBlank()) {
            syntaxErrors += "Template cannot be blank."
            return TemplateValidationResult(
                isValid = false,
                unknownTokens = emptyList(),
                syntaxErrors = syntaxErrors
            )
        }

        var inToken = false
        var tokenStart = -1

        for (i in template.indices) {
            when (template[i]) {
                '{' -> {
                    if (inToken) {
                        syntaxErrors += "Nested '{' at index $i."
                    } else {
                        inToken = true
                        tokenStart = i
                    }
                }
                '}' -> {
                    if (!inToken) {
                        syntaxErrors += "Unmatched '}' at index $i."
                    } else {
                        val tokenName = template.substring(tokenStart + 1, i)
                        if (tokenName.isEmpty()) {
                            syntaxErrors += "Empty token '{}' at index $tokenStart."
                        } else if (tokenName.any { it.isWhitespace() }) {
                            syntaxErrors += "Invalid whitespace inside token '{$tokenName}' at index $tokenStart."
                        } else if (tokenName !in SUPPORTED_TOKENS) {
                            unknownTokens += tokenName
                        }
                        inToken = false
                        tokenStart = -1
                    }
                }
            }
        }

        if (inToken) {
            syntaxErrors += "Unclosed '{' at index $tokenStart."
        }

        return TemplateValidationResult(
            isValid = syntaxErrors.isEmpty() && unknownTokens.isEmpty(),
            unknownTokens = unknownTokens.toList(),
            syntaxErrors = syntaxErrors
        )
    }

    /**
     * Renders a filename using a [TemplatePreset] and [metadata].
     */
    fun render(
        preset: TemplatePreset,
        metadata: FilenameMetadata,
        maxChars: Int = defaultMaxChars,
        maxBytes: Int = defaultMaxBytes
    ): String = render(
        template = preset.template,
        metadata = metadata,
        maxChars = maxChars,
        maxBytes = maxBytes
    )

    /**
     * Renders a sanitized filename from [template] and [metadata].
     *
     * Missing/blank token values are omitted and surrounding empty brackets or
     * dangling separators are cleaned up before filesystem sanitization.
     */
    fun render(
        template: String,
        metadata: FilenameMetadata,
        maxChars: Int = defaultMaxChars,
        maxBytes: Int = defaultMaxBytes
    ): String {
        require(maxChars > 0) { "maxChars must be positive." }
        require(maxBytes > 0) { "maxBytes must be positive." }

        val workLimit = workingCharLimit(maxChars)
        val cleanExt = sanitizeExtension(metadata.ext, MAX_EXTENSION_CHARS)
        val tokenValues = mapOf(
            "title" to sanitizeTokenValue(metadata.title, workLimit),
            "creator" to sanitizeTokenValue(metadata.creator, workLimit),
            "platform" to sanitizeTokenValue(metadata.platform, workLimit),
            "quality" to sanitizeTokenValue(metadata.quality, workLimit),
            "date" to sanitizeTokenValue(metadata.date, workLimit),
            "ext" to cleanExt,
            "duration" to sanitizeTokenValue(metadata.duration, workLimit),
            "index" to metadata.index?.toString().orEmpty()
        )

        val substituted = substituteTokensBounded(template, tokenValues, workLimit)
        val cleaned = cleanupEmptyArtifacts(substituted)
        val withFallback = if (cleanExt.isNotEmpty() && cleaned == ".$cleanExt") {
            "$FALLBACK_BASENAME.$cleanExt"
        } else {
            cleaned
        }
        return sanitizeFilename(withFallback, maxChars = maxChars, maxBytes = maxBytes)
    }

    /**
     * Sanitizes [rawName] for Android, FAT32, and exFAT filesystems:
     * - Strips control characters and illegal chars (`\/:*?"<>|`)
     * - Collapses consecutive whitespace into a single space
     * - Trims leading/trailing whitespace and dots
     * - Avoids reserved FAT32/Windows device names (including dotted stems and post-truncation stems)
     * - Enforces both [maxChars] and UTF-8 [maxBytes] while preserving the file extension
     */
    fun sanitizeFilename(
        rawName: String,
        maxChars: Int = defaultMaxChars,
        maxBytes: Int = defaultMaxBytes
    ): String {
        require(maxChars > 0) { "maxChars must be positive." }
        require(maxBytes > 0) { "maxBytes must be positive." }

        val boundedRaw = boundRawFilenameInput(rawName, workingCharLimit(maxChars))
        val stripped = collapseWhitespace(stripIllegalChars(boundedRaw))
            .trim { it.isWhitespace() || it == '.' }

        val (rawBase, rawExt) = splitBaseAndExtension(stripped)

        var base = collapseWhitespace(rawBase)
            .trim { it.isWhitespace() || it == '.' }

        val ext = sanitizeExtension(rawExt, MAX_EXTENSION_CHARS)

        if (base.isEmpty()) {
            base = FALLBACK_BASENAME
        } else {
            base = sanitizeReservedStem(base)
        }

        val extSuffix = if (ext.isNotEmpty()) ".$ext" else ""
        return truncatePreservingExtension(
            base = base,
            extSuffix = extSuffix,
            maxChars = maxChars,
            maxBytes = maxBytes
        )
    }

    /**
     * Resolves filename collisions against [existingNames] by appending ` (2)`, ` (3)`, etc.
     * before the file extension.
     *
     * Comparison is case-insensitive by default to match Android/FAT32/exFAT behavior.
     */
    fun resolveCollision(
        desiredName: String,
        existingNames: Collection<String>,
        caseInsensitive: Boolean = true,
        maxChars: Int = defaultMaxChars,
        maxBytes: Int = defaultMaxBytes
    ): String {
        val sanitizedDesired = sanitizeFilename(desiredName, maxChars = maxChars, maxBytes = maxBytes)
        val existingLookup = existingNames.mapTo(HashSet(existingNames.size)) { name ->
            if (caseInsensitive) name.lowercase(Locale.ROOT) else name
        }

        fun isTaken(candidate: String): Boolean {
            val key = if (caseInsensitive) candidate.lowercase(Locale.ROOT) else candidate
            return key in existingLookup
        }

        if (!isTaken(sanitizedDesired)) {
            return sanitizedDesired
        }

        val (rawBase, ext) = splitBaseAndExtension(sanitizedDesired)
        val rawExtSuffix = if (ext.isNotEmpty()) ".$ext" else ""
        val rawExtBytes = rawExtSuffix.toByteArray(Charsets.UTF_8).size
        val keptExtSuffix = if (
            rawExtSuffix.isNotEmpty() &&
            rawExtSuffix.length < maxChars &&
            rawExtBytes < maxBytes
        ) {
            rawExtSuffix
        } else {
            ""
        }
        val keptExtBytes = if (keptExtSuffix.isEmpty()) 0 else rawExtBytes
        val stemMaxChars = maxChars - keptExtSuffix.length
        val stemMaxBytes = maxBytes - keptExtBytes
        val cleanBase = rawBase.ifEmpty { FALLBACK_BASENAME }

        fun buildCandidateWithSuffix(counterSuffix: String): String? {
            val suffixBytes = counterSuffix.toByteArray(Charsets.UTF_8).size
            val availBaseChars = stemMaxChars - counterSuffix.length
            val availBaseBytes = stemMaxBytes - suffixBytes
            if (availBaseChars <= 0 || availBaseBytes <= 0) return null

            val stemPrefix = truncateString(cleanBase, availBaseChars, availBaseBytes)
                .trimEnd { it.isWhitespace() || it == '.' }
                .ifEmpty { truncateString(FALLBACK_BASENAME, availBaseChars, availBaseBytes) }
            if (stemPrefix.isEmpty()) return null

            val fullStem = stemPrefix + counterSuffix
            if (hasReservedFirstComponent(fullStem)) return null
            return fullStem + keptExtSuffix
        }

        val maxCounterAttempts = existingLookup.size + 64
        for (offset in 0 until maxCounterAttempts) {
            val counter = 2 + offset
            val digits = counter.toString()
            if (digits.length > stemMaxChars || digits.length > stemMaxBytes) {
                break
            }

            val candidate = buildCandidateWithSuffix(" ($counter)")
                ?: buildCandidateWithSuffix("_$counter")
                ?: buildCandidateWithSuffix(digits)
                ?: if (!hasReservedFirstComponent(digits)) digits + keptExtSuffix else null

            if (candidate != null && !isTaken(candidate)) {
                return candidate
            }
        }

        val alphabet = if (caseInsensitive) {
            "2345678901abcdefghijklmnopqrstuvwxyz_"
        } else {
            "2345678901abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_"
        }
        for (ch in alphabet) {
            val stem = ch.toString()
            if (stem.length <= stemMaxChars && 1 <= stemMaxBytes && !hasReservedFirstComponent(stem)) {
                val candidate = stem + keptExtSuffix
                if (!isTaken(candidate)) return candidate
            }
        }
        if (stemMaxChars >= 2 && stemMaxBytes >= 2) {
            for (c1 in alphabet) {
                for (c2 in alphabet) {
                    val stem = "$c1$c2"
                    if (!hasReservedFirstComponent(stem)) {
                        val candidate = stem + keptExtSuffix
                        if (!isTaken(candidate)) return candidate
                    }
                }
            }
        }

        throw IllegalStateException(
            "Unable to resolve filename collision for '$desiredName' within maxChars=$maxChars, maxBytes=$maxBytes."
        )
    }

    private fun workingCharLimit(maxChars: Int): Int =
        maxOf(MAX_INTERMEDIATE_CHARS, maxChars.coerceIn(1, MAX_BOUNDED_LIMIT) * 2)

    private fun boundRawFilenameInput(rawName: String, limit: Int): String {
        val cap = limit * 2
        if (rawName.length <= cap) return rawName
        val tailDot = rawName.lastIndexOf('.')
        val preserveTail = if (tailDot >= 0 && rawName.length - tailDot <= MAX_EXTENSION_CHARS) {
            rawName.substring(tailDot)
        } else {
            ""
        }
        var prefixEnd = (cap - preserveTail.length).coerceAtLeast(1)
        if (prefixEnd < rawName.length && rawName[prefixEnd - 1].isHighSurrogate()) {
            prefixEnd--
        }
        return rawName.substring(0, prefixEnd) + preserveTail
    }

    private fun substituteTokensBounded(
        template: String,
        tokenValues: Map<String, String>,
        workLimit: Int
    ): String {
        val tailDot = template.lastIndexOf('.')
        val tailStart = if (tailDot >= 0 && template.length - tailDot <= MAX_EXTENSION_CHARS) {
            tailDot
        } else {
            template.length
        }

        val sb = StringBuilder(minOf(template.length + 64, workLimit + MAX_EXTENSION_CHARS))
        var i = 0
        while (i < template.length) {
            if (sb.length >= workLimit && i < tailStart) {
                i = tailStart
                continue
            }

            if (template[i] == '{') {
                var end = i + 1
                var validTokenChars = true
                while (end < template.length && template[end] != '}') {
                    if (template[end] == '{' || template[end].isWhitespace()) {
                        validTokenChars = false
                        break
                    }
                    end++
                }
                if (validTokenChars && end < template.length && end > i + 1 && template[end] == '}') {
                    val key = template.substring(i + 1, end)
                    val replacement = tokenValues[key].orEmpty()
                    appendBounded(sb, replacement, if (i >= tailStart) workLimit + MAX_EXTENSION_CHARS else workLimit)
                    i = end + 1
                    continue
                }
            }

            val ch = template[i]
            if (ch.isWhitespace() || ch == '-') {
                var j = i
                var dashCount = 0
                while (j < template.length && (template[j].isWhitespace() || template[j] == '-')) {
                    if (template[j] == '-') dashCount++
                    j++
                }
                val collapsedRun = when {
                    dashCount >= 2 -> " - "
                    dashCount == 1 -> collapseWhitespace(template.substring(i, j))
                    else -> " "
                }
                sb.append(collapsedRun)
                i = j
                continue
            }
            if (ch == '_') {
                var j = i + 1
                while (j < template.length && template[j] == '_') j++
                sb.append('_')
                i = j
                continue
            }

            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    private fun appendBounded(sb: StringBuilder, text: String, limit: Int) {
        val remaining = limit - sb.length
        if (remaining <= 0 || text.isEmpty()) return
        if (text.length <= remaining) {
            sb.append(text)
            return
        }
        var end = remaining
        if (text[end - 1].isHighSurrogate()) end--
        if (end > 0) sb.append(text, 0, end)
    }

    private fun sanitizeTokenValue(value: String?, maxChars: Int): String {
        if (value.isNullOrBlank()) return ""
        val sb = StringBuilder(minOf(value.length, maxChars))
        var pendingSpace = false
        var i = 0
        while (i < value.length && sb.length < maxChars) {
            val ch = value[i]
            if (ch.code < 0x20 || ch.code == 0x7F || ch in ILLEGAL_CHARS) {
                if (ch.isWhitespace() && sb.isNotEmpty()) {
                    pendingSpace = true
                }
                i++
                continue
            }
            if (ch.isWhitespace()) {
                if (sb.isNotEmpty()) pendingSpace = true
                i++
                continue
            }
            if (pendingSpace) {
                if (sb.length + 1 >= maxChars) break
                sb.append(' ')
                pendingSpace = false
            }
            if (ch.isHighSurrogate() && i + 1 < value.length && value[i + 1].isLowSurrogate()) {
                if (sb.length + 2 > maxChars) break
                sb.append(ch)
                sb.append(value[i + 1])
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString().trim()
    }

    private fun sanitizeExtension(ext: String?, maxChars: Int): String {
        if (ext.isNullOrBlank()) return ""
        val stripped = stripIllegalChars(ext)
        val sb = StringBuilder(minOf(stripped.length, maxChars))
        for (ch in stripped) {
            if (ch.isWhitespace()) continue
            if (sb.length >= maxChars) break
            sb.append(ch)
        }
        return sb.toString().trim { it == '.' }
    }

    private fun stripIllegalChars(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch.code < 0x20 || ch.code == 0x7F || ch in ILLEGAL_CHARS) {
                continue
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    private fun collapseWhitespace(input: String): String {
        val sb = StringBuilder(input.length)
        var inWhitespace = false
        for (ch in input) {
            if (ch.isWhitespace()) {
                if (!inWhitespace) {
                    sb.append(' ')
                    inWhitespace = true
                }
            } else {
                sb.append(ch)
                inWhitespace = false
            }
        }
        return sb.toString()
    }

    private fun cleanupEmptyArtifacts(input: String): String {
        var result = input
        // Remove empty brackets left by missing optional tokens, e.g. "()" or "[]"
        result = removeEmptyDelimitedPairs(result, '(', ')')
        result = removeEmptyDelimitedPairs(result, '[', ']')
        // Linearly collapse repeated separators produced by omitted tokens
        result = collapseRepeatedDashSeparators(result)
        result = collapseRepeatedChar(result, '_')
        result = collapseWhitespace(result)
        // Trim dangling leading/trailing separators around the base name
        val trimmed = result.trim()
        val (base, ext) = if (
            trimmed.startsWith('.') &&
            trimmed.length > 1 &&
            trimmed.indexOf('.', 1) == -1 &&
            !trimmed.any { it.isWhitespace() }
        ) {
            "" to trimmed.substring(1)
        } else {
            splitBaseAndExtension(trimmed)
        }
        val cleanedBase = base.trim { it.isWhitespace() || it == '-' || it == '_' || it == '.' }
        return if (ext.isNotEmpty()) "$cleanedBase.$ext" else cleanedBase
    }

    private fun removeEmptyDelimitedPairs(input: String, open: Char, close: Char): String {
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            if (input[i] == open) {
                var j = i + 1
                while (j < input.length && input[j].isWhitespace()) {
                    j++
                }
                if (j < input.length && input[j] == close) {
                    i = j + 1
                    continue
                }
            }
            sb.append(input[i])
            i++
        }
        return sb.toString()
    }

    /** Linear replacement equivalent to `(?:\s*-\s*){2,}` -> `" - "` without regex recursion. */
    private fun collapseRepeatedDashSeparators(input: String): String {
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            if (input[i].isWhitespace() || input[i] == '-') {
                val runStart = i
                var dashCount = 0
                while (i < input.length && (input[i].isWhitespace() || input[i] == '-')) {
                    if (input[i] == '-') dashCount++
                    i++
                }
                if (dashCount >= 2) {
                    sb.append(" - ")
                } else {
                    sb.append(input, runStart, i)
                }
            } else {
                sb.append(input[i])
                i++
            }
        }
        return sb.toString()
    }

    private fun collapseRepeatedChar(input: String, target: Char): String {
        val sb = StringBuilder(input.length)
        var prevWasTarget = false
        for (ch in input) {
            if (ch == target) {
                if (!prevWasTarget) {
                    sb.append(ch)
                    prevWasTarget = true
                }
            } else {
                sb.append(ch)
                prevWasTarget = false
            }
        }
        return sb.toString()
    }

    private fun splitBaseAndExtension(filename: String): Pair<String, String> {
        val lastDot = filename.lastIndexOf('.')
        if (lastDot <= 0 || lastDot == filename.lastIndex) {
            return filename to ""
        }
        val extCandidate = filename.substring(lastDot + 1)
        if (extCandidate.any { it.isWhitespace() }) {
            return filename to ""
        }
        return filename.substring(0, lastDot) to extCandidate
    }

    private fun isReservedDeviceComponent(component: String): Boolean {
        val normalized = component.trim { it.isWhitespace() }.uppercase(Locale.ROOT)
        return normalized in RESERVED_DEVICE_NAMES
    }

    private fun hasReservedFirstComponent(stem: String): Boolean {
        val dotIndex = stem.indexOf('.')
        val firstComponent = if (dotIndex >= 0) stem.substring(0, dotIndex) else stem
        return isReservedDeviceComponent(firstComponent)
    }

    private fun sanitizeReservedStem(stem: String): String {
        if (stem.isEmpty()) return stem
        val dotIndex = stem.indexOf('.')
        val firstComponent = if (dotIndex >= 0) stem.substring(0, dotIndex) else stem
        if (!isReservedDeviceComponent(firstComponent)) return stem
        val safeFirst = "${firstComponent.trimEnd { it.isWhitespace() }}_"
        return if (dotIndex >= 0) safeFirst + stem.substring(dotIndex) else safeFirst
    }

    private fun ensureSafeStemWithinBudget(
        stem: String,
        maxChars: Int,
        maxBytes: Int
    ): String {
        val dotIndex = stem.indexOf('.')
        val firstComponent = if (dotIndex >= 0) stem.substring(0, dotIndex) else stem
        if (!isReservedDeviceComponent(firstComponent)) return stem

        val appended = sanitizeReservedStem(stem)
        val retruncated = truncateString(appended, maxChars, maxBytes)
            .trimEnd { it.isWhitespace() || it == '.' }
        if (retruncated.isNotEmpty() && !hasReservedFirstComponent(retruncated)) {
            return retruncated
        }

        val trimmedFirst = firstComponent.trimEnd { it.isWhitespace() }
        val replacedFirst = if (trimmedFirst.length > 1) {
            trimmedFirst.dropLast(1) + "_"
        } else {
            "_"
        }
        val replaced = if (dotIndex >= 0) replacedFirst + stem.substring(dotIndex) else replacedFirst
        return truncateString(replaced, maxChars, maxBytes)
            .trimEnd { it.isWhitespace() || it == '.' }
            .ifEmpty { truncateString(FALLBACK_BASENAME, maxChars, maxBytes) }
    }

    private fun truncatePreservingExtension(
        base: String,
        extSuffix: String,
        maxChars: Int,
        maxBytes: Int
    ): String {
        val extBytes = extSuffix.toByteArray(Charsets.UTF_8).size
        val allowedBaseChars = (maxChars - extSuffix.length).coerceAtLeast(0)
        val allowedBaseBytes = (maxBytes - extBytes).coerceAtLeast(0)

        if (allowedBaseChars == 0 || allowedBaseBytes == 0) {
            // Extension cannot fit alongside a non-empty stem; guarantee non-empty ASCII fallback when budget permits.
            val stemOnly = truncateString(base, maxChars, maxBytes)
                .trimEnd { it.isWhitespace() || it == '.' }
                .ifEmpty { truncateString(FALLBACK_BASENAME, maxChars, maxBytes) }
            return ensureSafeStemWithinBudget(stemOnly, maxChars, maxBytes)
        }

        val truncatedBase = truncateString(base, allowedBaseChars, allowedBaseBytes)
            .trimEnd { it.isWhitespace() || it == '.' }
            .ifEmpty { truncateString(FALLBACK_BASENAME, allowedBaseChars, allowedBaseBytes) }

        val safeBase = ensureSafeStemWithinBudget(truncatedBase, allowedBaseChars, allowedBaseBytes)
        return safeBase + extSuffix
    }

    private fun truncateString(text: String, maxChars: Int, maxBytes: Int): String {
        if (text.length <= maxChars && text.toByteArray(Charsets.UTF_8).size <= maxBytes) {
            return text
        }

        val sb = StringBuilder()
        var charCount = 0
        var byteCount = 0
        var i = 0

        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            val cpChars = Character.charCount(codePoint)
            val cpBytes = utf8ByteLength(codePoint)

            if (charCount + cpChars > maxChars || byteCount + cpBytes > maxBytes) {
                break
            }

            sb.appendCodePoint(codePoint)
            charCount += cpChars
            byteCount += cpBytes
            i += cpChars
        }

        return sb.toString()
    }

    private fun utf8ByteLength(codePoint: Int): Int = when {
        codePoint <= 0x7F -> 1
        codePoint <= 0x7FF -> 2
        codePoint <= 0xFFFF -> 3
        else -> 4
    }

    companion object {
        const val DEFAULT_MAX_CHARS: Int = 180
        const val DEFAULT_MAX_BYTES: Int = 255
        const val FALLBACK_BASENAME: String = "download"

        private const val MAX_INTERMEDIATE_CHARS: Int = 8_192
        private const val MAX_BOUNDED_LIMIT: Int = 65_536
        private const val MAX_EXTENSION_CHARS: Int = 64

        val SUPPORTED_TOKENS: Set<String> = setOf(
            "title",
            "creator",
            "platform",
            "quality",
            "date",
            "ext",
            "duration",
            "index"
        )

        private val ILLEGAL_CHARS: Set<Char> = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')

        private val RESERVED_DEVICE_NAMES: Set<String> = setOf(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
        )
    }
}
