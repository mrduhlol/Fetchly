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

    private const val MAX_DEPTH = 64

    private class JsonParser(private val input: String) {
        private var pos = 0
        private var depth = 0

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
            if (++depth > MAX_DEPTH) {
                throw IllegalArgumentException("JSON nesting depth exceeds maximum of $MAX_DEPTH")
            }
            try {
                expect('{')
                val map = LinkedHashMap<String, Any?>()
                skipWhitespace()
                if (peek() == '}') {
                    pos++
                    return map
                }
                while (true) {
                    skipWhitespace()
                    val key = parseString()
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
            if (++depth > MAX_DEPTH) {
                throw IllegalArgumentException("JSON nesting depth exceeds maximum of $MAX_DEPTH")
            }
            try {
                expect('[')
                val list = ArrayList<Any?>()
                skipWhitespace()
                if (peek() == ']') {
                    pos++
                    return list
                }
                while (true) {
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
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > input.length) {
                                    throw IllegalArgumentException("Incomplete unicode escape at position $pos")
                                }
                                val hex = input.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Invalid unicode escape '\\u$hex'")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid escape character '\\$esc' at position ${pos - 1}")
                        }
                    }
                    ch.code < 0x20 -> {
                        throw IllegalArgumentException("Unescaped control character in string at position ${pos - 1}")
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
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
