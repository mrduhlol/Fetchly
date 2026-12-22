package com.fetchly.app.data.net.preflight

import com.fetchly.app.data.net.PublicOnlyDns
import java.io.IOException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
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
    private val transport: PreflightTransport = HttpPreflightTransport,
    private val ttlMs: Long = 300_000L,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Entry(val result: PreflightResult, val storedAt: Long)
    private val cache = ConcurrentHashMap<String, Entry>()

    init {
        require(ttlMs >= 0)
    }

    /** Blocking. HTTP errors are returned uncached and transport exceptions propagate. */
    fun probe(url: String): PreflightResult {
        val start = clock()
        cache[url]?.let {
            if (start - it.storedAt in 0L until ttlMs) return it.result.copy(cached = true)
            cache.remove(url, it)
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
            cache.forEach { (key, entry) ->
                if (end - entry.storedAt >= ttlMs) cache.remove(key, entry)
            }
            cache[url] = Entry(result, end)
            while (cache.size > MAX_CACHE_SIZE) {
                val oldestKey = cache.entries.minByOrNull { it.value.storedAt }?.key ?: break
                cache.remove(oldestKey)
            }
        }
        return result
    }

    fun invalidate(url: String) {
        cache.remove(url)
    }

    fun clear() = cache.clear()

    private companion object {
        const val MAX_CACHE_SIZE = 128
        val CONTENT_RANGE = Regex("""bytes +[0-9]+-[0-9]+/([0-9]+)""", RegexOption.IGNORE_CASE)
        val STRONG_ETAG = Regex("\"[^\u0000-\u0020\"\u007f]*\"")
    }
}

private object HttpPreflightTransport : PreflightTransport {
    private val client = OkHttpClient.Builder()
        .dns(PublicOnlyDns)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    override fun execute(url: String, method: String, headers: Map<String, String>): PreflightResponse {
        var target = URL(url)
        repeat(6) {
            if (target.protocol != "https" && target.protocol != "http") {
                throw IOException("Unsupported protocol: ${target.protocol}")
            }
            if (target.host.isBlank()) {
                throw IOException("Blank host")
            }
            val request = Request.Builder()
                .url(target.toString())
                .method(method, null)
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
            client.newCall(request).execute().use { response ->
                val status = response.code
                val location = response.header("Location")?.trim()
                if (status in listOf(301, 302, 303, 307, 308) && !location.isNullOrBlank()) {
                    target = URL(target, location)
                } else {
                    val fields = response.headers.names().associateWith { name ->
                        response.headers.values(name).joinToString(", ")
                    }
                    return PreflightResponse(target.toString(), status, fields)
                }
            }
        }
        throw IOException("Too many redirects")
    }
}
