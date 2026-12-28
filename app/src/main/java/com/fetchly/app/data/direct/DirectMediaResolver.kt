package com.fetchly.app.data.direct

import com.fetchly.app.domain.util.MimeTypes
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

sealed interface DirectResult {
    data class File(
        val url: String,
        val mime: String?,
        val sizeBytes: Long?,
        val filename: String?,
    ) : DirectResult

    data object NotDirect : DirectResult
}

interface DirectProbe {
    suspend fun resolve(url: String): DirectResult
}

/**
 * One cheap question: is this URL a plain media file that can be saved as-is,
 * or does it deserve the full yt-dlp treatment?
 *
 * HEAD first (no bytes downloaded); when the server refuses HEAD or answers
 * without a content type, a single ranged GET asks for the first byte and
 * reads the total size from Content-Range. Anything that is not a media mime
 * (web pages, JSON APIs, …) is NotDirect, which sends the link to the engine.
 */
class DirectMediaResolver(
    http: OkHttpClient,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val timeoutMillis: Long = TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS),
) : DirectProbe {

    private val client = http.newBuilder()
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .build()

    override suspend fun resolve(url: String): DirectResult = withContext(io) {
        val httpUrl = url.toHttpUrlOrNull() ?: return@withContext DirectResult.NotDirect
        // HEAD and its fallback share one budget. An unknown shared link must
        // not wait twice for a dead probe before the real extractor starts.
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        if (System.nanoTime() >= deadline) return@withContext DirectResult.NotDirect

        val headVerdict = try {
            execute(Request.Builder().url(httpUrl).head().build(), deadline, ::classify)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: UnknownHostException) {
            return@withContext DirectResult.NotDirect
        } catch (_: SSLException) {
            return@withContext DirectResult.NotDirect
        } catch (_: Throwable) {
            null
        }
        if (headVerdict != null) return@withContext headVerdict
        if (System.nanoTime() >= deadline) return@withContext DirectResult.NotDirect

        val rangedVerdict = try {
            execute(
                Request.Builder().url(httpUrl).header("Range", "bytes=0-0").get().build(),
                deadline,
                ::classify,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        rangedVerdict ?: DirectResult.NotDirect
    }

    private suspend fun <T> execute(
        request: Request,
        deadlineNanos: Long,
        transform: (Response) -> T,
    ): T = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        call.timeout().deadlineNanoTime(deadlineNanos)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching { response.use(transform) }
                if (cont.isActive) {
                    result.fold(
                        onSuccess = { cont.resume(it) },
                        onFailure = { cont.resumeWithException(it) },
                    )
                }
            }
        })
    }

    /** null = HEAD was unusable, so a ranged GET is worth trying. */
    private fun classify(response: Response): DirectResult? {
        if (response.code !in 200..299) return null
        val rawType = response.header("Content-Type")?.trim() ?: return null
        val mime = rawType.substringBefore(';').trim().lowercase()
        if (mime.isEmpty()) return null
        if (!MimeTypes.isMediaMime(mime)) return DirectResult.NotDirect
        val finalUrl = response.request.url.toString()
        return DirectResult.File(
            url = finalUrl,
            mime = mime,
            sizeBytes = totalSize(response),
            filename = dispositionFilename(response) ?: pathFilename(finalUrl),
        )
    }

    private fun totalSize(response: Response): Long? {
        if (response.code == 206) {
            val contentRange = response.header("Content-Range")?.trim() ?: return null
            val match = CONTENT_RANGE.matchEntire(contentRange) ?: return null
            return match.groupValues[1].toLongOrNull()?.takeIf { it > 0 }
        }
        return response.header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it > 0 }
    }

    private fun dispositionFilename(response: Response): String? {
        val value = response.header("Content-Disposition") ?: return null
        val params = parseDispositionParams(value)
        params["filename*"]?.let { encoded ->
            decodeRfc5987(encoded)?.let(::sanitizeFilename)?.let { return it }
        }
        return params["filename"]?.let(::sanitizeFilename)
    }

    private fun parseDispositionParams(header: String): Map<String, String> {
        val params = LinkedHashMap<String, String>()
        val firstSemi = header.indexOf(';')
        val firstPart = if (firstSemi >= 0) header.substring(0, firstSemi) else header
        var i = if ('=' in firstPart) 0 else if (firstSemi >= 0) firstSemi + 1 else return params
        val n = header.length
        while (i < n) {
            while (i < n && (header[i] == ';' || header[i].isWhitespace())) i++
            if (i >= n) break
            val nameStart = i
            while (i < n && header[i] != '=' && header[i] != ';') i++
            val name = header.substring(nameStart, i).trim().lowercase()
            if (i >= n || header[i] == ';') continue
            i++ // skip '='
            while (i < n && header[i].isWhitespace()) i++
            val value = if (i < n && header[i] == '"') {
                i++ // skip opening '"'
                val sb = StringBuilder()
                while (i < n) {
                    val c = header[i++]
                    if (c == '\\' && i < n) {
                        sb.append(header[i++])
                    } else if (c == '"') {
                        break
                    } else {
                        sb.append(c)
                    }
                }
                while (i < n && header[i] != ';') i++
                sb.toString()
            } else {
                val valStart = i
                while (i < n && header[i] != ';') i++
                header.substring(valStart, i).trim()
            }
            if (name.isNotEmpty() && name !in params) {
                params[name] = value
            }
        }
        return params
    }

    private fun decodeRfc5987(raw: String): String? {
        val firstQuote = raw.indexOf('\'')
        val secondQuote = if (firstQuote >= 0) raw.indexOf('\'', firstQuote + 1) else -1
        val charsetName = if (secondQuote >= 0) raw.substring(0, firstQuote).trim() else "UTF-8"
        val encoded = if (secondQuote >= 0) raw.substring(secondQuote + 1) else raw
        val charset = runCatching {
            if (charsetName.isEmpty()) Charsets.UTF_8 else Charset.forName(charsetName)
        }.getOrDefault(Charsets.UTF_8)
        return runCatching { percentDecode(encoded, charset) }.getOrNull()
    }

    private fun percentDecode(input: String, charset: Charset): String {
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        val n = input.length
        while (i < n) {
            if (input[i] == '%' && i + 2 < n) {
                val hi = Character.digit(input[i + 1], 16)
                val lo = Character.digit(input[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val cp = Character.codePointAt(input, i)
            out.write(String(Character.toChars(cp)).toByteArray(charset))
            i += Character.charCount(cp)
        }
        return String(out.toByteArray(), charset)
    }

    private fun sanitizeFilename(raw: String): String? {
        val noControl = raw.filterNot { it.isISOControl() }
        val base = noControl
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()
        if (base.isEmpty() || base == "." || base == "..") return null
        return base
    }

    private fun pathFilename(url: String): String? =
        runCatching { URI(url).path }.getOrNull()
            ?.substringAfterLast('/')
            ?.let(::sanitizeFilename)

    companion object {
        const val TIMEOUT_SECONDS = 5L
        private val CONTENT_RANGE = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)
    }
}
