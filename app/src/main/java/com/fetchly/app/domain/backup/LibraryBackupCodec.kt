package com.fetchly.app.domain.backup

import java.security.MessageDigest

data class BackupPayload(
    val schemaVersion: Int = LibraryBackupCodec.CURRENT_SCHEMA_VERSION,
    val exportedAtMillis: Long,
    val entries: List<BackupEntry>,
    val savedTemplates: List<String>,
    val queuedUrls: List<String>
)

data class BackupEntry(
    val id: String,
    val url: String,
    val title: String,
    val platform: String,
    val mediaType: String,
    val sizeBytes: Long,
    val createdAtMillis: Long
)

object LibraryBackupCodec {
    const val CURRENT_SCHEMA_VERSION = 1
    const val MAX_INPUT_CHARS = 8 * 1024 * 1024
    const val MAX_NESTING_DEPTH = 64
    const val MAX_STRING_LENGTH = 65_536
    const val MAX_COLLECTION_ELEMENTS = 20_000
    private const val MAX_TOTAL_ELEMENTS = 100_000

    private const val KEY_SCHEMA_VERSION = "schemaVersion"
    private const val KEY_EXPORTED_AT_MILLIS = "exportedAtMillis"
    private const val KEY_ENTRIES = "entries"
    private const val KEY_SAVED_TEMPLATES = "savedTemplates"
    private const val KEY_QUEUED_URLS = "queuedUrls"
    private const val KEY_CHECKSUM = "checksum"

    private const val KEY_ID = "id"
    private const val KEY_URL = "url"
    private const val KEY_TITLE = "title"
    private const val KEY_PLATFORM = "platform"
    private const val KEY_MEDIA_TYPE = "mediaType"
    private const val KEY_SIZE_BYTES = "sizeBytes"
    private const val KEY_CREATED_AT_MILLIS = "createdAtMillis"

    fun encode(payload: BackupPayload): String {
        val canonicalBody = buildCanonicalPayloadJson(payload)
        val checksum = sha256Hex(canonicalBody)

        val sb = StringBuilder(canonicalBody.length + checksum.length + 24)
        sb.append('{')
        sb.append(canonicalBody, 1, canonicalBody.length - 1)
        sb.append(',')
        appendJsonString(sb, KEY_CHECKSUM)
        sb.append(':')
        appendJsonString(sb, checksum)
        sb.append('}')
        return sb.toString()
    }

    fun decode(json: String): Result<BackupPayload> = runCatching {
        if (json.length > MAX_INPUT_CHARS) {
            throw IllegalArgumentException(
                "Backup JSON exceeds maximum allowed size of $MAX_INPUT_CHARS characters"
            )
        }
        val root = JsonParser(json).parseRootObject()

        val schemaVersion = root.requireInt(KEY_SCHEMA_VERSION)
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw IllegalArgumentException(
                "Unsupported backup schema version: $schemaVersion (expected $CURRENT_SCHEMA_VERSION)"
            )
        }

        val exportedAtMillis = root.requireLong(KEY_EXPORTED_AT_MILLIS)
        val entries = root.requireList(KEY_ENTRIES).map { item ->
            @Suppress("UNCHECKED_CAST")
            val obj = item as? Map<String, Any?>
                ?: throw IllegalArgumentException("Each entry in '$KEY_ENTRIES' must be a JSON object")
            BackupEntry(
                id = obj.requireString(KEY_ID),
                url = obj.requireString(KEY_URL),
                title = obj.requireString(KEY_TITLE),
                platform = obj.requireString(KEY_PLATFORM),
                mediaType = obj.requireString(KEY_MEDIA_TYPE),
                sizeBytes = obj.requireLong(KEY_SIZE_BYTES),
                createdAtMillis = obj.requireLong(KEY_CREATED_AT_MILLIS)
            )
        }
        val savedTemplates = root.requireStringList(KEY_SAVED_TEMPLATES)
        val queuedUrls = root.requireStringList(KEY_QUEUED_URLS)
        val actualChecksum = root.requireString(KEY_CHECKSUM)

        val payload = BackupPayload(
            schemaVersion = schemaVersion,
            exportedAtMillis = exportedAtMillis,
            entries = entries,
            savedTemplates = savedTemplates,
            queuedUrls = queuedUrls
        )

        val expectedChecksum = sha256Hex(buildCanonicalPayloadJson(payload))
        if (!constantTimeEquals(expectedChecksum, actualChecksum.lowercase())) {
            throw IllegalArgumentException("Backup checksum verification failed: payload may be corrupted or tampered")
        }

        payload
    }

    private fun buildCanonicalPayloadJson(payload: BackupPayload): String {
        val sb = StringBuilder()
        sb.append('{')
        appendField(sb, KEY_SCHEMA_VERSION) { sb.append(payload.schemaVersion) }
        sb.append(',')
        appendField(sb, KEY_EXPORTED_AT_MILLIS) { sb.append(payload.exportedAtMillis) }
        sb.append(',')
        appendField(sb, KEY_ENTRIES) {
            sb.append('[')
            payload.entries.forEachIndexed { index, entry ->
                if (index > 0) sb.append(',')
                appendEntry(sb, entry)
            }
            sb.append(']')
        }
        sb.append(',')
        appendField(sb, KEY_SAVED_TEMPLATES) { appendStringList(sb, payload.savedTemplates) }
        sb.append(',')
        appendField(sb, KEY_QUEUED_URLS) { appendStringList(sb, payload.queuedUrls) }
        sb.append('}')
        return sb.toString()
    }

    private fun appendEntry(sb: StringBuilder, entry: BackupEntry) {
        sb.append('{')
        appendField(sb, KEY_ID) { appendJsonString(sb, entry.id) }
        sb.append(',')
        appendField(sb, KEY_URL) { appendJsonString(sb, entry.url) }
        sb.append(',')
        appendField(sb, KEY_TITLE) { appendJsonString(sb, entry.title) }
        sb.append(',')
        appendField(sb, KEY_PLATFORM) { appendJsonString(sb, entry.platform) }
        sb.append(',')
        appendField(sb, KEY_MEDIA_TYPE) { appendJsonString(sb, entry.mediaType) }
        sb.append(',')
        appendField(sb, KEY_SIZE_BYTES) { sb.append(entry.sizeBytes) }
        sb.append(',')
        appendField(sb, KEY_CREATED_AT_MILLIS) { sb.append(entry.createdAtMillis) }
        sb.append('}')
    }

    private fun appendStringList(sb: StringBuilder, values: List<String>) {
        sb.append('[')
        values.forEachIndexed { index, value ->
            if (index > 0) sb.append(',')
            appendJsonString(sb, value)
        }
        sb.append(']')
    }

    private inline fun appendField(sb: StringBuilder, key: String, writeValue: () -> Unit) {
        appendJsonString(sb, key)
        sb.append(':')
        writeValue()
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u")
                        sb.append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val v = byte.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return hex.toString()
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )

    private fun Map<String, Any?>.requireString(key: String): String {
        val value = this[key] ?: throw IllegalArgumentException("Missing required field '$key'")
        return value as? String
            ?: throw IllegalArgumentException("Field '$key' must be a string")
    }

    private fun Map<String, Any?>.requireInt(key: String): Int {
        val value = requireLong(key)
        if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) {
            throw IllegalArgumentException("Field '$key' out of Int range: $value")
        }
        return value.toInt()
    }

    private fun Map<String, Any?>.requireLong(key: String): Long {
        val value = this[key] ?: throw IllegalArgumentException("Missing required field '$key'")
        return when (value) {
            is Long -> value
            is Int -> value.toLong()
            else -> throw IllegalArgumentException("Field '$key' must be an integer")
        }
    }

    private fun Map<String, Any?>.requireList(key: String): List<Any?> {
        val value = this[key] ?: throw IllegalArgumentException("Missing required field '$key'")
        @Suppress("UNCHECKED_CAST")
        return value as? List<Any?>
            ?: throw IllegalArgumentException("Field '$key' must be an array")
    }

    private fun Map<String, Any?>.requireStringList(key: String): List<String> {
        return requireList(key).map { item ->
            item as? String
                ?: throw IllegalArgumentException("Elements of '$key' must be strings")
        }
    }

    private class JsonParser(private val input: String) {
        private var pos = 0
        private var depth = 0
        private var totalElements = 0

        fun parseRootObject(): Map<String, Any?> {
            skipWhitespace()
            val value = parseObject()
            skipWhitespace()
            if (pos != input.length) {
                throw IllegalArgumentException("Unexpected trailing characters at position $pos")
            }
            return value
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= input.length) {
                throw IllegalArgumentException("Unexpected end of JSON input")
            }
            return when (input[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected character '${input[pos]}' at position $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            if (++depth > MAX_NESTING_DEPTH) {
                throw IllegalArgumentException("JSON nesting depth exceeds maximum of $MAX_NESTING_DEPTH")
            }
            try {
                expect('{')
                val map = LinkedHashMap<String, Any?>()
                skipWhitespace()
                if (peek() == '}') {
                    pos++
                    return map
                }
                var entryCount = 0
                while (true) {
                    if (++entryCount > MAX_COLLECTION_ELEMENTS || ++totalElements > MAX_TOTAL_ELEMENTS) {
                        throw IllegalArgumentException(
                            "JSON object exceeds maximum allowed element count of $MAX_COLLECTION_ELEMENTS"
                        )
                    }
                    skipWhitespace()
                    val key = parseString()
                    if (map.containsKey(key)) {
                        throw IllegalArgumentException("Duplicate JSON key '$key' at position $pos")
                    }
                    skipWhitespace()
                    expect(':')
                    val value = parseValue()
                    map[key] = value
                    skipWhitespace()
                    when (peek()) {
                        ',' -> pos++
                        '}' -> {
                            pos++
                            return map
                        }
                        else -> throw IllegalArgumentException("Expected ',' or '}' at position $pos")
                    }
                }
            } finally {
                depth--
            }
        }

        private fun parseArray(): List<Any?> {
            if (++depth > MAX_NESTING_DEPTH) {
                throw IllegalArgumentException("JSON nesting depth exceeds maximum of $MAX_NESTING_DEPTH")
            }
            try {
                expect('[')
                val list = ArrayList<Any?>()
                skipWhitespace()
                if (peek() == ']') {
                    pos++
                    return list
                }
                var elementCount = 0
                while (true) {
                    if (++elementCount > MAX_COLLECTION_ELEMENTS || ++totalElements > MAX_TOTAL_ELEMENTS) {
                        throw IllegalArgumentException(
                            "JSON array exceeds maximum allowed element count of $MAX_COLLECTION_ELEMENTS"
                        )
                    }
                    list.add(parseValue())
                    skipWhitespace()
                    when (peek()) {
                        ',' -> pos++
                        ']' -> {
                            pos++
                            return list
                        }
                        else -> throw IllegalArgumentException("Expected ',' or ']' at position $pos")
                    }
                }
            } finally {
                depth--
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= input.length) {
                            throw IllegalArgumentException("Unterminated escape sequence")
                        }
                        when (val esc = input[pos++]) {
                            '"' -> appendCharChecked(sb, '"')
                            '\\' -> appendCharChecked(sb, '\\')
                            '/' -> appendCharChecked(sb, '/')
                            'b' -> appendCharChecked(sb, '\b')
                            'f' -> appendCharChecked(sb, '\u000C')
                            'n' -> appendCharChecked(sb, '\n')
                            'r' -> appendCharChecked(sb, '\r')
                            't' -> appendCharChecked(sb, '\t')
                            'u' -> {
                                val code = parseHex4()
                                val unit = code.toChar()
                                when {
                                    unit.isLowSurrogate() -> throw IllegalArgumentException(
                                        "Unexpected lone low surrogate '\\u${code.toString(16).padStart(4, '0')}' at position ${pos - 4}"
                                    )
                                    unit.isHighSurrogate() -> {
                                        if (pos + 6 > input.length || input[pos] != '\\' || input[pos + 1] != 'u') {
                                            throw IllegalArgumentException(
                                                "Unpaired high surrogate '\\u${code.toString(16).padStart(4, '0')}' at position ${pos - 4}"
                                            )
                                        }
                                        pos += 2
                                        val lowCode = parseHex4()
                                        val lowUnit = lowCode.toChar()
                                        if (!lowUnit.isLowSurrogate()) {
                                            throw IllegalArgumentException(
                                                "Invalid low surrogate '\\u${lowCode.toString(16).padStart(4, '0')}' at position ${pos - 4}"
                                            )
                                        }
                                        appendSurrogatePairChecked(sb, unit, lowUnit)
                                    }
                                    else -> appendCharChecked(sb, unit)
                                }
                            }
                            else -> throw IllegalArgumentException("Invalid escape character '\\$esc' at position ${pos - 1}")
                        }
                    }
                    ch.code < 0x20 -> {
                        throw IllegalArgumentException("Unescaped control character in string at position ${pos - 1}")
                    }
                    ch.isLowSurrogate() -> {
                        throw IllegalArgumentException("Unexpected lone low surrogate in string at position ${pos - 1}")
                    }
                    ch.isHighSurrogate() -> {
                        if (pos >= input.length || !input[pos].isLowSurrogate()) {
                            throw IllegalArgumentException("Unpaired high surrogate in string at position ${pos - 1}")
                        }
                        val low = input[pos++]
                        appendSurrogatePairChecked(sb, ch, low)
                    }
                    else -> appendCharChecked(sb, ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseHex4(): Int {
            if (pos + 4 > input.length) {
                throw IllegalArgumentException("Incomplete unicode escape at position $pos")
            }
            var value = 0
            for (i in 0 until 4) {
                val ch = input[pos + i]
                val digit = when (ch) {
                    in '0'..'9' -> ch - '0'
                    in 'a'..'f' -> ch - 'a' + 10
                    in 'A'..'F' -> ch - 'A' + 10
                    else -> throw IllegalArgumentException(
                        "Invalid unicode escape '\\u${input.substring(pos, pos + 4)}' at position $pos"
                    )
                }
                value = (value shl 4) or digit
            }
            pos += 4
            return value
        }

        private fun appendCharChecked(sb: StringBuilder, ch: Char) {
            if (sb.length + 1 > MAX_STRING_LENGTH) {
                throw IllegalArgumentException("JSON string exceeds maximum length of $MAX_STRING_LENGTH")
            }
            sb.append(ch)
        }

        private fun appendSurrogatePairChecked(sb: StringBuilder, high: Char, low: Char) {
            if (sb.length + 2 > MAX_STRING_LENGTH) {
                throw IllegalArgumentException("JSON string exceeds maximum length of $MAX_STRING_LENGTH")
            }
            sb.append(high)
            sb.append(low)
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= input.length || input[pos] !in '0'..'9') {
                throw IllegalArgumentException("Invalid number at position $start")
            }
            if (input[pos] == '0') {
                pos++
            } else {
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }
            var isFloating = false
            if (peek() == '.') {
                isFloating = true
                pos++
                if (pos >= input.length || input[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Invalid fractional number at position $start")
                }
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }
            if (peek() == 'e' || peek() == 'E') {
                isFloating = true
                pos++
                if (peek() == '+' || peek() == '-') pos++
                if (pos >= input.length || input[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Invalid exponent in number at position $start")
                }
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }
            val token = input.substring(start, pos)
            return if (isFloating) {
                token.toDouble()
            } else {
                token.toLong()
            }
        }

        private fun parseLiteral(expected: String, result: Any?): Any? {
            if (!input.regionMatches(pos, expected, 0, expected.length)) {
                throw IllegalArgumentException("Unexpected token at position $pos")
            }
            pos += expected.length
            return result
        }

        private fun expect(ch: Char) {
            if (pos >= input.length || input[pos] != ch) {
                throw IllegalArgumentException("Expected '$ch' at position $pos")
            }
            pos++
        }

        private fun peek(): Char? = if (pos < input.length) input[pos] else null

        private fun skipWhitespace() {
            while (pos < input.length && input[pos] in charArrayOf(' ', '\t', '\r', '\n')) {
                pos++
            }
        }
    }
}
