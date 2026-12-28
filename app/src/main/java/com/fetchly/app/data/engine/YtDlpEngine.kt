package com.fetchly.app.data.engine

import android.content.Context
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What the repository needs from the engine: extraction as raw JSON. */
interface LinkExtractor {
    suspend fun extract(url: String): String
}

sealed interface EngineDownload {
    data class Ok(val file: File) : EngineDownload
    data object Cancelled : EngineDownload
    data class Failed(val message: String) : EngineDownload
}

/**
 * Kotlin facade over the Chaquopy-packaged `fetchly_yt` module.
 *
 * Every call runs on [io]; Python starts lazily, exactly once. The engine
 * never throws at the caller: failures come back as JSON `ok:false`
 * (extract) or [EngineDownload.Failed] (download), always keeping the raw
 * yt-dlp message so the app can name the real cause.
 */
class YtDlpEngine(
    private val context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : LinkExtractor {

    @Volatile
    private var cachedModule: PyObject? = null

    /** e.g. "2026.08.19", or "missing" when the wheel didn't ship. */
    suspend fun engineVersion(): String = withContext(io) {
        runCatching { module().callAttr("version").toString() }.getOrDefault("missing")
    }

    suspend fun warmUp() = withContext(io) {
        runCatching { module().callAttr("warmup") }
        Unit
    }

    override suspend fun extract(url: String): String = withContext(io) {
        runCatching {
            module().callAttr("extract", url).toString()
        }.getOrElse { exc ->
            if (exc is CancellationException) throw exc
            failureJson(exc.message ?: "The engine crashed while resolving this link.")
        }
    }

    suspend fun download(
        pageUrl: String,
        formatId: String,
        destDir: File,
        prefix: String,
        hook: DownloadHook,
    ): EngineDownload = withContext(io) {
        destDir.mkdirs()
        val raw = runCatching {
            module().callAttr(
                "download",
                pageUrl,
                formatId,
                destDir.absolutePath,
                prefix,
                hook,
            ).toString()
        }.getOrElse { exc ->
            if (exc is CancellationException) throw exc
            return@withContext EngineDownload.Failed(
                exc.message ?: "The engine crashed while downloading."
            )
        }
        parseDownloadResult(raw, destDir)
    }

    private val updatesDir get() = File(context.noBackupFilesDir, "engine-updates").absolutePath

    suspend fun maintenance(action: String): String = withContext(io) {
        runMaintenance(
            action = action,
            updatesDir = updatesDir,
            loadVersion = { module().callAttr("version").toString() },
            invokeUpdates = { act, dir, current ->
                Python.getInstance().getModule("engine_updates").callAttr(act, dir, current).toString()
            },
        )
    }

    @Synchronized
    private fun module(): PyObject {
        cachedModule?.let { return it }
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(context.applicationContext))
        }
        val python = Python.getInstance()
        python.getModule("engine_updates").callAttr("activate", updatesDir)
        return python.getModule(MODULE).also { cachedModule = it }
    }

    companion object {
        private const val MODULE = "fetchly_yt"
        private val MAINTENANCE_ACTIONS = setOf("status", "check", "install", "reset")

        internal fun parseDownloadResult(raw: String, destDir: File): EngineDownload {
            val json = runCatching { JSONObject(raw) }.getOrNull()
                ?: return EngineDownload.Failed("The engine returned unreadable data.")
            if (json.optBoolean("ok", false)) {
                val path = json.optString("path").trim()
                val file = path.takeIf { it.isNotEmpty() }?.let(::File)
                    ?: return EngineDownload.Failed("The download finished but reported no file.")
                if (!file.exists()) {
                    return EngineDownload.Failed("The download finished but the file is missing.")
                }
                if (!file.isFile) {
                    return EngineDownload.Failed("The download finished but reported an invalid output.")
                }
                val canonicalDir = runCatching { destDir.canonicalFile }.getOrNull()
                    ?: return EngineDownload.Failed("The download finished but the destination path couldn't be verified.")
                val canonicalFile = runCatching { file.canonicalFile }.getOrNull()
                    ?: return EngineDownload.Failed("The download finished but the file path couldn't be verified.")
                if (canonicalFile == canonicalDir || !canonicalFile.toPath().startsWith(canonicalDir.toPath())) {
                    return EngineDownload.Failed("The download reported a file outside the destination directory.")
                }
                return EngineDownload.Ok(canonicalFile)
            }
            if (json.optBoolean("cancelled", false)) return EngineDownload.Cancelled
            return EngineDownload.Failed(
                json.optString("error").takeIf { it.isNotBlank() }
                    ?: "The engine reported a failure without a message."
            )
        }

        internal fun runMaintenance(
            action: String,
            updatesDir: String,
            loadVersion: () -> String,
            invokeUpdates: (action: String, updatesDir: String, current: String) -> String,
        ): String {
            require(action in MAINTENANCE_ACTIONS)
            return runCatching {
                val current = loadVersion()
                invokeUpdates(action, updatesDir, current)
            }.getOrElse { exc ->
                if (exc is CancellationException) throw exc
                failureJson(exc.message ?: "Couldn't maintain the download engine.")
            }
        }

        private fun failureJson(message: String): String =
            """{"ok":false,"error":${JSONObject.quote(message)}}"""
    }
}
