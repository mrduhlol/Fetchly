package com.fetchly.app.data.repository

/**
 * Turns the engine's raw error text into one honest, human sentence.
 *
 * This table is the fix for v1.8's failure mode — a generic "couldn't
 * retrieve media information" fallback that hid the real cause. Rules are
 * checked in order, most specific first; the tests pin both the exact
 * strings and the order (unsupported URL first, DRM before sign-in, age
 * before sign-in).
 */
object ResolveErrors {

    fun messageFor(raw: String?): String {
        val original = (raw ?: "").trim()
        val text = original.lowercase()
        val body = URL_PATTERN.replace(text, " ")
        return when {
            hasAny(text, "unsupported url", "no suitable extractor") ->
                "This source isn't supported yet."

            DRM_WORD.containsMatchIn(body) ->
                "This media is DRM-protected, so it can't be downloaded."

            AGE_WORD.containsMatchIn(body) &&
                (CONFIRM_WORD.containsMatchIn(body) || RESTRICTED_WORD.containsMatchIn(body)) ->
                "This video is age-restricted. Fetchly can't sign in, so it can't download it."

            hasAny(body, "not a bot", "captcha", "cloudflare challenge", "bot check") ->
                "The source is asking for a bot check. Try again later or open the link in your browser."

            HTTP_429.containsMatchIn(body) || hasAny(body, "too many requests", "rate limit", "rate-limit") ->
                "The source is limiting requests. Wait a little, then try again."

            hasAny(body, "private video", "login required", "members-only", "requires authentication") ||
                SIGN_IN_WORD.containsMatchIn(body) ||
                LOG_IN_WORD.containsMatchIn(body) ||
                COOKIES_AUTH.containsMatchIn(body) ->
                "This media isn't publicly available. It needs a sign-in, or it's private."

            hasAny(body, "available in your country") ||
                GEO_BLOCK.containsMatchIn(body) ||
                REGION_BLOCK.containsMatchIn(body) ->
                "The source says this media isn't available in your region."

            hasAny(body, "video unavailable", "does not exist") ||
                REMOVED_WORD.containsMatchIn(body) ||
                HTTP_NOT_FOUND.containsMatchIn(body) ->
                "The source says this media doesn't exist or has been removed."

            hasAny(
                body,
                "unable to extract", "player response",
                "failed to parse", "javascript runtime", "challenge solving",
            ) || NSIG_WORD.containsMatchIn(body) ||
                PRECONDITION_WORD.containsMatchIn(body) ||
                SIGNATURE_ENGINE_ERROR.containsMatchIn(body) ->
                "The source changed how it serves this media and Fetchly's engine couldn't " +
                    "read it. Check for an engine update in Settings, then try again."

            hasAny(
                body,
                "timed out", "timeout", "getaddrinfo", "connection", "network",
                "temporary failure", "proxy",
            ) ->
                "Couldn't reach the source. Check your connection and try again."

            else -> fallback(original)
        }
    }

    private fun fallback(raw: String): String {
        val trimmed = raw.replace(WHITESPACE, " ").trim().take(160)
        return if (trimmed.isEmpty()) {
            "Fetchly couldn't read this link."
        } else {
            "Fetchly couldn't read this link. The engine said: \"$trimmed\""
        }
    }

    private fun hasAny(text: String, vararg parts: String): Boolean = parts.any { it in text }

    private val WHITESPACE = Regex("\\s+")
    private val URL_PATTERN = Regex("""https?://\S+""")
    private val DRM_WORD = Regex("""\bdrm\b""")
    private val AGE_WORD = Regex("""\bage\b""")
    private val CONFIRM_WORD = Regex("""\bconfirm\b""")
    private val RESTRICTED_WORD = Regex("""\brestricted\b""")
    private val HTTP_429 = Regex("""\bhttp(?:\s+error)?\s+429\b|\bstatus(?:\s+code)?\s*[:=]?\s*429\b|\berror\s+429\b""")
    private val SIGN_IN_WORD = Regex("""\bsign[- ]in\b""")
    private val LOG_IN_WORD = Regex("""\blog[- ]in\b""")
    private val COOKIES_AUTH = Regex(
        """--cookies\b|cookies-from-browser|\b(?:need|needs|require|requires|required|pass|passing|provide|using|use|export)\s+cookies\b|\bcookies\s+(?:are\s+)?(?:needed|required)\b"""
    )
    private val GEO_BLOCK = Regex("""\bgeo[- ]?(?:blocked|block|restricted|restriction|fenced|lock|locked)\b""")
    private val REGION_BLOCK = Regex(
        """\b(?:not available|unavailable|blocked|restricted)\s+in\s+(?:your\s+)?(?:country|region|location)\b|\bregion[- ]?(?:locked|blocked|restricted)\b"""
    )
    private val REMOVED_WORD = Regex("""\bremoved\b""")
    private val HTTP_NOT_FOUND = Regex(
        """\bhttp(?:\s+error)?\s+(?:404|410)\b|\bstatus(?:\s+code)?\s*[:=]?\s*(?:404|410)\b|\berror\s+(?:404|410)\b|\b(?:404\s+not\s+found|410\s+gone)\b"""
    )
    private val NSIG_WORD = Regex("""\bnsig\b""")
    private val PRECONDITION_WORD = Regex("""\bprecondition\b""")
    private val SIGNATURE_ENGINE_ERROR = Regex(
        """\b(?:signature\s+(?:extraction|function|cipher|decipher)|(?:extract|decipher)\s+(?:\w+\s+)?signature)\b"""
    )
}
