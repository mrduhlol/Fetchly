package com.fetchly.app.domain.templates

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
        val cleanExt = sanitizeExtension(metadata.ext)
        val tokenValues = mapOf(
            "title" to sanitizeTokenValue(metadata.title),
            "creator" to sanitizeTokenValue(metadata.creator),
            "platform" to sanitizeTokenValue(metadata.platform),
            "quality" to sanitizeTokenValue(metadata.quality),
            "date" to sanitizeTokenValue(metadata.date),
            "ext" to cleanExt,
            "duration" to sanitizeTokenValue(metadata.duration),
            "index" to metadata.index?.toString().orEmpty()
        )

        val substituted = TOKEN_REGEX.replace(template) { match ->
            val key = match.groupValues[1]
            tokenValues[key] ?: ""
        }

        val cleaned = cleanupEmptyArtifacts(substituted, knownExt = cleanExt)
        val withFallback = if (cleanExt.isNotEmpty() && cleaned == ".$cleanExt") {
            "download.$cleanExt"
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
     * - Avoids reserved FAT32/Windows device names
     * - Enforces both [maxChars] and UTF-8 [maxBytes] while preserving the file extension
     */
    fun sanitizeFilename(
        rawName: String,
        maxChars: Int = defaultMaxChars,
        maxBytes: Int = defaultMaxBytes
    ): String {
        require(maxChars > 0) { "maxChars must be positive." }
        require(maxBytes > 0) { "maxBytes must be positive." }

        val stripped = stripIllegalChars(rawName)
            .replace(WHITESPACE_REGEX, " ")
            .trim { it == ' ' || it == '.' }

        val (rawBase, rawExt) = splitBaseAndExtension(stripped)

        var base = rawBase
            .replace(WHITESPACE_REGEX, " ")
            .trim { it == ' ' || it == '.' }

        val ext = sanitizeExtension(rawExt)

        if (base.isEmpty()) {
            base = FALLBACK_BASENAME
        } else if (base.uppercase() in RESERVED_DEVICE_NAMES) {
            base = "${base}_"
        }

        val extSuffix = if (ext.isNotEmpty()) ".$ext" else ""
        val truncated = truncatePreservingExtension(
            base = base,
            extSuffix = extSuffix,
            maxChars = maxChars,
            maxBytes = maxBytes
        )
        val (finalBase, finalExt) = splitBaseAndExtension(truncated)
        if (finalBase.uppercase() in RESERVED_DEVICE_NAMES) {
            val finalExtSuffix = if (finalExt.isNotEmpty()) ".$finalExt" else ""
            return truncatePreservingExtension(
                base = "${finalBase}_",
                extSuffix = finalExtSuffix,
                maxChars = maxChars,
                maxBytes = maxBytes
            )
        }
        return truncated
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
            if (caseInsensitive) name.lowercase() else name
        }

        fun isTaken(candidate: String): Boolean {
            val key = if (caseInsensitive) candidate.lowercase() else candidate
            return key in existingLookup
        }

        if (!isTaken(sanitizedDesired)) {
            return sanitizedDesired
        }

        val (base, ext) = splitBaseAndExtension(sanitizedDesired)
        val extSuffix = if (ext.isNotEmpty()) ".$ext" else ""

        var counter = 2
        while (counter < Int.MAX_VALUE) {
            val collisionSuffix = " ($counter)$extSuffix"
            val suffixBytes = collisionSuffix.toByteArray(Charsets.UTF_8).size
            if (collisionSuffix.length >= maxChars || suffixBytes >= maxBytes) {
                throw IllegalStateException(
                    "Cannot resolve collision for '$sanitizedDesired' within maxChars=$maxChars, maxBytes=$maxBytes."
                )
            }
            val candidate = truncatePreservingExtension(
                base = base.ifEmpty { FALLBACK_BASENAME },
                extSuffix = collisionSuffix,
                maxChars = maxChars,
                maxBytes = maxBytes
            )
            if (!isTaken(candidate)) {
                return candidate
            }
            counter++
        }
        throw IllegalStateException("Exhausted collision suffixes for '$sanitizedDesired'.")
    }

    private fun sanitizeTokenValue(value: String?): String {
        if (value.isNullOrBlank()) return ""
        return stripIllegalChars(value)
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    private fun sanitizeExtension(ext: String?): String {
        if (ext.isNullOrBlank()) return ""
        return stripIllegalChars(ext)
            .replace(WHITESPACE_REGEX, "")
            .trim { it == '.' }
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

    private fun cleanupEmptyArtifacts(input: String, knownExt: String = ""): String {
        var result = input
        // Remove empty brackets left by missing optional tokens, e.g. "()" or "[]"
        result = result.replace(EMPTY_PARENS_REGEX, "")
        result = result.replace(EMPTY_BRACKETS_REGEX, "")
        // Collapse repeated separators produced by omitted tokens
        result = result.replace(REPEATED_DASH_SEP_REGEX, " - ")
        result = result.replace(REPEATED_UNDERSCORE_REGEX, "_")
        result = result.replace(WHITESPACE_REGEX, " ")
        // Trim dangling leading/trailing separators around the base name
        val trimmed = result.trim()
        val (base, ext) = when {
            knownExt.isNotEmpty() && trimmed.endsWith(".$knownExt") -> {
                trimmed.removeSuffix(".$knownExt") to knownExt
            }
            trimmed.startsWith('.') && trimmed.length > 1 && trimmed.indexOf('.', 1) == -1 && !trimmed.any { it.isWhitespace() } -> {
                "" to trimmed.substring(1)
            }
            else -> splitBaseAndExtension(trimmed)
        }
        val cleanedBase = base.trim { it == ' ' || it == '-' || it == '_' || it == '.' }
        return if (ext.isNotEmpty()) "$cleanedBase.$ext" else cleanedBase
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
            // Extension itself meets or exceeds the limit; truncate the full string safely.
            return truncateString(base + extSuffix, maxChars, maxBytes)
        }

        val truncatedBase = truncateString(base, allowedBaseChars, allowedBaseBytes)
            .trimEnd { it == ' ' || it == '.' }
            .ifEmpty { truncateString(FALLBACK_BASENAME, allowedBaseChars, allowedBaseBytes) }

        return truncatedBase + extSuffix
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

        private val TOKEN_REGEX = Regex("\\{([^{}\\s]+)\\}")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val EMPTY_PARENS_REGEX = Regex("\\(\\s*\\)")
        private val EMPTY_BRACKETS_REGEX = Regex("\\[\\s*\\]")
        private val REPEATED_DASH_SEP_REGEX = Regex("\\s+-(?:\\s+-)+\\s+")
        private val REPEATED_UNDERSCORE_REGEX = Regex("_{2,}")

        private val RESERVED_DEVICE_NAMES: Set<String> = setOf(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
        )
    }
}
