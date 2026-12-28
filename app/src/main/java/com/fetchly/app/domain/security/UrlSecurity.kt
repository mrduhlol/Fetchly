package com.fetchly.app.domain.security

import java.net.InetAddress
import java.net.URI

sealed interface UrlValidation {
    data class Valid(val url: String) : UrlValidation
    data class Invalid(val reason: String) : UrlValidation
}

/**
 * What Fetchly accepts as a fetch input: one http(s) URL, nothing else.
 *
 * Local/private hosts are refused so a pasted link can never make the phone
 * hit something on its own network. Invalid reasons are user-facing copy and
 * say exactly what is wrong.
 */
object UrlSecurity {
    const val MAX_URL_LENGTH = 2048

    fun validate(raw: String?): UrlValidation {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return UrlValidation.Invalid("Paste a link first.")
        if (text.length > MAX_URL_LENGTH) {
            return UrlValidation.Invalid("That link is too long to be a media link.")
        }
        if (text.any { it.isWhitespace() }) {
            return UrlValidation.Invalid("That doesn't look like a link — it contains spaces.")
        }
        val uri = runCatching { URI(text) }.getOrNull()
            ?: return UrlValidation.Invalid("That doesn't look like a link.")
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return UrlValidation.Invalid(
                if (scheme == null) {
                    "That doesn't look like a link — links need to start with http:// or https://."
                } else {
                    "Only http and https links are supported."
                }
            )
        }
        val host = (uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: authorityHost(uri))
            .orEmpty()
        if (host.isEmpty()) return UrlValidation.Invalid("That doesn't look like a complete link.")
        if (isPrivateOrLocalHost(host)) {
            return UrlValidation.Invalid("Local network links aren't supported.")
        }
        return UrlValidation.Valid(text)
    }

    /**
     * Java's URI refuses to call numeric-short hosts like "127.1" or
     * "0x7f000001" a host, so those come back null. Pull the host part out of
     * the authority by hand so the private-address check still sees it.
     */
    private fun authorityHost(uri: URI): String? {
        val authority = uri.rawAuthority ?: return null
        val hostPort = authority.substringAfterLast('@')
        if (hostPort.isEmpty()) return null
        val host = if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close < 0) return null
            hostPort.substring(1, close)
        } else {
            hostPort.substringBefore(':')
        }
        return host.ifEmpty { null }
    }

    /**
     * Share sheets and clipboards carry prose, emoji and punctuation around
     * the link. Pull the first usable http(s) URL out of it.
     */
    fun extractFirstUrl(text: String?): String? {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) return null
        for (match in URL_CANDIDATE.findAll(t)) {
            val candidate = trimJunk(match.value)
            if (candidate.isEmpty()) continue
            val result = validate(candidate)
            if (result is UrlValidation.Valid) return result.url
        }
        return null
    }

    fun urlCandidates(text: String?): List<String> = URL_CANDIDATE.findAll(text.orEmpty())
        .map { trimJunk(it.value) }.filter { it.isNotEmpty() }.toList()

    /**
     * The first http(s) candidate before validation — lets the UI explain
     * *why* a shared link was refused instead of silently doing nothing.
     */
    fun firstUrlCandidate(text: String?): String? {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) return null
        for (match in URL_CANDIDATE.findAll(t)) {
            val candidate = trimJunk(match.value)
            if (candidate.isNotEmpty()) return candidate
        }
        return null
    }

    private fun trimJunk(raw: String): String {
        var end = raw.length
        while (end > 0) {
            val cp = Character.codePointBefore(raw, end)
            if (!isTrailingJunkCodePoint(cp)) break
            end -= Character.charCount(cp)
        }
        return raw.substring(0, end)
    }

    private fun isTrailingJunkCodePoint(cp: Int): Boolean {
        if (cp <= 127) return cp.toChar() in TRAILING_JUNK
        // Variation selectors (e.g. U+FE0F attached to emoji) are stripped.
        if (cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return true
        return when (Character.getType(cp).toByte()) {
            Character.UPPERCASE_LETTER,
            Character.LOWERCASE_LETTER,
            Character.TITLECASE_LETTER,
            Character.MODIFIER_LETTER,
            Character.OTHER_LETTER,
            Character.DECIMAL_DIGIT_NUMBER,
            Character.LETTER_NUMBER,
            Character.OTHER_NUMBER,
            Character.NON_SPACING_MARK,
            Character.COMBINING_SPACING_MARK -> false
            else -> true
        }
    }

    /**
     * True for loopback, LAN, link-local and other non-public addresses —
     * including the many textual forms an IPv4 address can take
     * ("127.1", "2130706433", "0x7f000001") and IPv6 special/transition literals.
     * A pasted link must never make the phone hit something on its own
     * network.
     */
    fun isPrivateOrLocalHost(host: String): Boolean {
        val h = host.lowercase().trim('[', ']').trimEnd('.')
        if (h.isEmpty()) return true
        // Reject percent-encoded hosts (e.g. %31%32%37.0.0.1) and IPv6 zone IDs.
        if ('%' in h) return true
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
        if (h.contains(':')) return isPrivateIpv6(h)
        parseIpv4(h)?.let { value -> return isNonPublicIpv4(value) }
        return false
    }

    /**
     * Unified non-public CIDR check shared with DNS resolution so host-literal
     * checks and resolved [InetAddress] checks enforce the exact same policy.
     */
    fun isNonPublicAddress(address: InetAddress): Boolean {
        val bytes = address.address
        return when (bytes.size) {
            4 -> {
                val value = ((bytes[0].toLong() and 0xFF) shl 24) or
                    ((bytes[1].toLong() and 0xFF) shl 16) or
                    ((bytes[2].toLong() and 0xFF) shl 8) or
                    (bytes[3].toLong() and 0xFF)
                isNonPublicIpv4(value)
            }
            16 -> {
                val hextets = IntArray(8) { i ->
                    ((bytes[i * 2].toInt() and 0xFF) shl 8) or (bytes[i * 2 + 1].toInt() and 0xFF)
                }
                isNonPublicIpv6(hextets)
            }
            else -> true // fail closed on unexpected address lengths
        }
    }

    // ---------------------------------------------------- address literals

    private fun isNonPublicIpv4(value: Long): Boolean {
        val a = ((value shr 24) and 0xFF).toInt()
        val b = ((value shr 16) and 0xFF).toInt()
        val c = ((value shr 8) and 0xFF).toInt()
        return a == 0 || // 0.0.0.0/8 "this" network
            a == 10 || // 10.0.0.0/8 RFC 1918
            (a == 100 && b in 64..127) || // 100.64.0.0/10 CGNAT (RFC 6598)
            a == 127 || // 127.0.0.0/8 loopback
            (a == 169 && b == 254) || // 169.254.0.0/16 link-local
            (a == 172 && b in 16..31) || // 172.16.0.0/12 RFC 1918
            (a == 192 && b == 0 && c == 0) || // 192.0.0.0/24 IETF protocol assignments
            (a == 192 && b == 0 && c == 2) || // 192.0.2.0/24 TEST-NET-1
            (a == 192 && b == 168) || // 192.168.0.0/16 RFC 1918
            (a == 198 && b in 18..19) || // 198.18.0.0/15 benchmarking
            (a == 198 && b == 51 && c == 100) || // 198.51.100.0/24 TEST-NET-2
            (a == 203 && b == 0 && c == 113) || // 203.0.113.0/24 TEST-NET-3
            a in 224..239 || // 224.0.0.0/4 multicast
            a >= 240 // 240.0.0.0/4 reserved (incl. 255.255.255.255)
    }

    /**
     * inet_aton-style parsing: 1–4 dot-separated parts, each decimal,
     * octal ("0177") or hex ("0x7f"); the last part absorbs the remaining
     * bytes ("127.1" == 127.0.0.1). Returns null when the text isn't a
     * numeric address at all (e.g. an ordinary hostname).
     */
    private fun parseIpv4(host: String): Long? {
        val parts = host.split('.')
        if (parts.isEmpty() || parts.size > 4) return null
        var value = 0L
        parts.forEachIndexed { index, part ->
            val isLast = index == parts.size - 1
            val bits = if (isLast) 8 * (4 - index) else 8
            val max = if (bits >= 32) 0xFFFF_FFFFL else (1L shl bits) - 1
            val parsed = parseIpv4Part(part) ?: return null
            if (parsed !in 0L..max) return null
            value = (value shl bits) or parsed
        }
        return value
    }

    private fun parseIpv4Part(part: String): Long? {
        if (part.isEmpty()) return null
        val parsed = when {
            part.startsWith("0x") || part.startsWith("0X") -> {
                val digits = part.drop(2)
                if (digits.isEmpty() || !digits.all(::isHexDigit)) return null
                digits.toLongOrNull(16)
            }
            part.length > 1 && part.startsWith("0") -> {
                val digits = part.drop(1)
                if (!digits.all { it in '0'..'7' }) return null
                digits.toLongOrNull(8)
            }
            else -> {
                if (!part.all { it in '0'..'9' }) return null
                part.toLongOrNull(10)
            }
        }
        return parsed?.takeIf { it >= 0L }
    }

    private fun isHexDigit(c: Char): Boolean =
        c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun isPrivateIpv6(host: String): Boolean {
        val hextets = expandIpv6(host) ?: return true // fail closed on unparseable IPv6 literals
        return isNonPublicIpv6(hextets)
    }

    private fun isNonPublicIpv6(h: IntArray): Boolean {
        if (h.size != 8) return true
        val first = h[0]
        if ((first and 0xFE00) == 0xFC00) return true // fc00::/7 unique local
        if ((first and 0xFFC0) == 0xFE80) return true // fe80::/10 link-local
        if ((first and 0xFFC0) == 0xFEC0) return true // fec0::/10 deprecated site-local
        if ((first and 0xFF00) == 0xFF00) return true // ff00::/8 multicast
        if (first == 0x2002) return true // 2002::/16 6to4
        if (first == 0x2001 && h[1] == 0x0000) return true // 2001::/32 Teredo
        if (first == 0x0064 && h[1] == 0xFF9B &&
            h[2] == 0 && h[3] == 0 && h[4] == 0 && h[5] == 0
        ) return true // 64:ff9b::/96 NAT64 well-known prefix
        if (first == 0x0064 && h[1] == 0xFF9B && h[2] == 0x0001) return true // 64:ff9b:1::/48 NAT64 local-use
        // ::/96 — covers ::/128, ::1/128, and ::a.b.c.d (IPv4-compatible)
        if (h[0] == 0 && h[1] == 0 && h[2] == 0 && h[3] == 0 && h[4] == 0 && h[5] == 0) return true
        // ::ffff:0:0/96 IPv4-mapped (::ffff:a.b.c.d)
        if (h[0] == 0 && h[1] == 0 && h[2] == 0 && h[3] == 0 && h[4] == 0 && h[5] == 0xFFFF) {
            val mapped = (h[6].toLong() shl 16) or h[7].toLong()
            return isNonPublicIpv4(mapped)
        }
        // ::ffff:0:0:0/96 IPv4-translated (::ffff:0:a.b.c.d)
        if (h[0] == 0 && h[1] == 0 && h[2] == 0 && h[3] == 0 && h[4] == 0xFFFF && h[5] == 0) return true
        return false
    }

    /** Full 8-hextet expansion of an IPv6 literal; null when not parseable. */
    private fun expandIpv6(host: String): IntArray? {
        if (host.isEmpty() || '%' in host) return null
        val doubleColon = host.contains("::")
        if (doubleColon && host.indexOf("::") != host.lastIndexOf("::")) return null
        val sides = host.split("::", limit = 2)

        fun parseSide(side: String, allowEmbeddedIpv4AtEnd: Boolean): List<Int>? {
            if (side.isEmpty()) return emptyList()
            val tokens = side.split(':')
            val out = ArrayList<Int>(tokens.size + 1)
            tokens.forEachIndexed { index, token ->
                if (token.isEmpty()) return null
                if (token.contains('.')) {
                    if (!allowEmbeddedIpv4AtEnd || index != tokens.lastIndex) return null
                    val quad = parseIpv4(token) ?: return null
                    out += ((quad shr 16) and 0xFFFF).toInt()
                    out += (quad and 0xFFFF).toInt()
                } else {
                    if (token.length > 4 || !token.all(::isHexDigit)) return null
                    val value = token.toIntOrNull(16) ?: return null
                    if (value !in 0..0xFFFF) return null
                    out += value
                }
            }
            return out
        }

        val left = parseSide(sides[0], allowEmbeddedIpv4AtEnd = !doubleColon) ?: return null
        val right = if (doubleColon) {
            parseSide(sides.getOrElse(1) { "" }, allowEmbeddedIpv4AtEnd = true) ?: return null
        } else {
            emptyList()
        }
        val missing = 8 - left.size - right.size
        if (!doubleColon && missing != 0) return null
        if (doubleColon && missing <= 0) return null
        val result = IntArray(8)
        var pos = 0
        for (v in left) result[pos++] = v
        if (doubleColon) pos += missing
        for (v in right) result[pos++] = v
        return result
    }

    private val URL_CANDIDATE = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private const val TRAILING_JUNK = ".,;:!?'\")]}>…"
}
