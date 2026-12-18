package com.fetchly.app.data.net.preflight

import com.fetchly.app.data.net.isPrivateAddress
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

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
        }
        return result
    }

    fun invalidate(url: String) {
        cache.remove(url)
    }

    fun clear() = cache.clear()

    private companion object {
        val CONTENT_RANGE = Regex("""bytes +[0-9]+-[0-9]+/([0-9]+)""", RegexOption.IGNORE_CASE)
        val STRONG_ETAG = Regex("\"[^\u0000-\u0020\"\u007f]*\"")
    }
}

private object HttpPreflightTransport : PreflightTransport {
    override fun execute(url: String, method: String, headers: Map<String, String>): PreflightResponse {
        var target = URL(url)
        repeat(6) {
            require(target.protocol == "https" || target.protocol == "http")
            require(target.host.isNotBlank())
            if (InetAddress.getAllByName(target.host).any(::isPrivateAddress)) {
                throw IOException("Private address blocked")
            }
            val connection = target.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                connection.requestMethod = method
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                val status = connection.responseCode
                val location = connection.getHeaderField("Location")
                if (status in listOf(301, 302, 303, 307, 308) && location != null) {
                    target = URL(target, location)
                } else {
                    val fields = connection.headerFields.mapNotNull { (name, values) ->
                        if (name == null) null else name to values.joinToString(", ")
                    }.toMap()
                    return PreflightResponse(target.toString(), status, fields)
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }
}
