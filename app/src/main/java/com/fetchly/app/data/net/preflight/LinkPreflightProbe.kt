package com.fetchly.app.data.net.preflight

import com.fetchly.app.data.net.PublicOnlyDns
import java.io.IOException
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class PreflightResult(
    val finalUrl: String,
    val statusCode: Int,
    val contentType: String?,
    val contentLengthBytes: Long?,
    val supportsByteRanges: Boolean,
    val strongEtag: String?,
    val turboEligible: Boolean,
    val latencyMs: Long,
    val cached: Boolean,
)

data class PreflightResponse(
    val finalUrl: String,
    val statusCode: Int,
    val headers: Map<String, String> = emptyMap(),
) {
    fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.trim()
}

fun interface PreflightTransport {
    fun execute(url: String, method: String, headers: Map<String, String>): PreflightResponse
}

class LinkPreflightProbe(
    private val transport: PreflightTransport = OkHttpPreflightTransport(),
    private val ttlMs: Long = 300_000L,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Entry(val result: PreflightResult, val storedAt: Long)

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries
    }

    init {
        require(ttlMs >= 0)
        require(maxEntries > 0)
    }

    /** Blocking. HTTP errors are returned uncached and transport exceptions propagate. */
    fun probe(url: String): PreflightResult {
        val start = clock()
        if (ttlMs > 0) {
            val cachedResult = synchronized(cacheLock) {
                val entry = cache[url]
                when {
                    entry == null -> null
                    start - entry.storedAt in 0L until ttlMs -> entry.result.copy(cached = true)
                    else -> {
                        cache.remove(url)
                        null
                    }
                }
            }
            if (cachedResult != null) return cachedResult
        }
        val headers = mapOf("Accept-Encoding" to "identity")
        val head = transport.execute(url, "HEAD", headers)
        val response = if (head.statusCode == 405) {
            transport.execute(head.finalUrl, "GET", headers + ("Range" to "bytes=0-0"))
        } else head
        val end = clock()
        val partial = response.statusCode == 206
        // A partial response's Content-Length describes only the returned slice.
        val length = if (partial) {
            CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty())
                ?.groupValues?.get(1)?.toLongOrNull()
        } else response.header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }
        val ranges = partial || response.header("Accept-Ranges")?.split(',')
            ?.any { it.trim().equals("bytes", true) } == true
        val result = PreflightResult(
            finalUrl = response.finalUrl,
            statusCode = response.statusCode,
            contentType = response.header("Content-Type"),
            contentLengthBytes = length,
            supportsByteRanges = ranges,
            strongEtag = response.header("ETag")?.takeIf { STRONG_ETAG.matches(it) },
            turboEligible = ranges && length != null && length >= 2L * 1024 * 1024,
            latencyMs = (end - start).coerceAtLeast(0),
            cached = false,
        )
        if (ttlMs > 0 && response.statusCode in 200..299) {
            synchronized(cacheLock) {
                val iterator = cache.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next().value
                    if (end - entry.storedAt !in 0L until ttlMs) {
                        iterator.remove()
                    }
                }
                cache[url] = Entry(result, end)
            }
        }
        return result
    }

    fun invalidate(url: String) {
        synchronized(cacheLock) {
            cache.remove(url)
        }
    }

    fun clear() {
        synchronized(cacheLock) {
            cache.clear()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 64
        private val CONTENT_RANGE = Regex("""bytes +[0-9]+-[0-9]+/([0-9]+)""", RegexOption.IGNORE_CASE)
        private val STRONG_ETAG = Regex("\"[^\u0000-\u0020\"\u007f]*\"")
    }
}

/**
 * OkHttp-backed preflight transport pinned to [PublicOnlyDns] so DNS validation
 * and socket connection share the exact same resolved address (no TOCTOU rebinding).
 */
internal class OkHttpPreflightTransport(
    client: OkHttpClient = defaultClient(),
) : PreflightTransport {

    private val effectiveClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override fun execute(url: String, method: String, headers: Map<String, String>): PreflightResponse {
        var currentUrl = url.toHttpUrlOrNull()
            ?: throw IOException("Unsupported or invalid preflight URL")
        val callTimeoutMs = if (effectiveClient.callTimeoutMillis > 0) {
            effectiveClient.callTimeoutMillis.toLong()
        } else {
            DEFAULT_CALL_TIMEOUT_MS
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(callTimeoutMs)

        repeat(MAX_REDIRECTS + 1) {
            if (System.nanoTime() >= deadline) {
                throw IOException("Preflight request timed out")
            }
            val requestBuilder = Request.Builder()
                .url(currentUrl)
                .method(method, null)
            headers.forEach { (name, value) -> requestBuilder.header(name, value) }

            val call = effectiveClient.newCall(requestBuilder.build())
            call.timeout().deadlineNanoTime(deadline)
            call.execute().use { response ->
                val status = response.code
                val location = response.header("Location")
                if (status in REDIRECT_CODES && location != null) {
                    val trimmed = location.trim()
                    val nextUrl = trimmed.takeIf { it.isNotEmpty() }?.let { currentUrl.resolve(it) }
                        ?: throw IOException("Invalid or non-HTTP redirect target")
                    currentUrl = nextUrl
                } else {
                    val fields = response.headers.toMultimap()
                        .mapValues { (_, values) -> values.joinToString(", ") }
                    return PreflightResponse(currentUrl.toString(), status, fields)
                }
            }
        }
        throw IOException("Too many redirects")
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private const val CONNECT_TIMEOUT_SECONDS = 5L
        private const val READ_TIMEOUT_SECONDS = 5L
        private const val DEFAULT_CALL_TIMEOUT_MS = 15_000L
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(PublicOnlyDns)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(DEFAULT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
