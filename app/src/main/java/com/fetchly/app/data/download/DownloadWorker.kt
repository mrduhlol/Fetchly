package com.fetchly.app.data.download

import android.Manifest
import android.app.Notification
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import com.fetchly.app.FetchlyApp
import com.fetchly.app.data.engine.DownloadHook
import com.fetchly.app.data.engine.DownloadProgress
import com.fetchly.app.data.engine.EngineDownload
import com.fetchly.app.data.repository.ResolveOutcome
import com.fetchly.app.domain.model.DownloadStatus
import com.fetchly.app.domain.model.HistoryEntry
import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.QualityOption
import com.fetchly.app.domain.model.StreamRef
import com.fetchly.app.domain.resolve.OptionMatcher
import com.fetchly.app.domain.util.Filenames
import com.fetchly.app.domain.util.FormatSize
import com.fetchly.app.domain.util.MediaSniffer
import com.fetchly.app.domain.util.MimeTypes
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

/**
 * Runs one download, from the stored history row to a file in the user's
 * media library.
 *
 * Shape of a run: streams are fetched by yt-dlp (or straight over OkHttp for
 * probed direct files), assembled with FFmpegKit when more than one part
 * arrived, verified against real magic bytes, and published through
 * MediaStore. A 403/410-style refusal re-resolves the link once before the
 * user ever hears about it; network failures return `Result.retry()` a
 * bounded number of times. The row is the source of truth throughout:
 * COMPLETED and CANCELLED are never overwritten, and every failure keeps both
 * the honest sentence and the raw engine text.
 */
class DownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val graph get() = (applicationContext as FetchlyApp).graph

    /** Stage text and numbers shown to WorkManager and the notification. */
    private val stage = AtomicReference<String?>(null)
    private val latest = AtomicReference(DownloadProgress(0L, 0L, 0.0))

    private val activeHooks = ConcurrentHashMap.newKeySet<DownloadHook>()

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_DOWNLOAD_ID) ?: return Result.failure()
        return DownloadRunGate.serial(id) { runDownload() }
    }

    private suspend fun runDownload(): Result = withDownloadCancellation(::cancelActiveWork) {
        try {
            executeWork()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            inputData.getString(KEY_DOWNLOAD_ID)?.let { id ->
                graph.history.finish(id, DownloadStatus.FAILED,
                    "The download was interrupted. Open Fetchly and Retry to continue.",
                    failure.message, System.currentTimeMillis())
            }
            Result.failure()
        }
    }

    private suspend fun executeWork(): Result {
        val id = inputData.getString(KEY_DOWNLOAD_ID)?.takeIf { it.isNotBlank() }
            ?: return Result.failure()
        val history = graph.history

        val loaded = history.getById(id) ?: return Result.success()
        if (loaded.status == DownloadStatus.COMPLETED) return Result.success()

        // QUEUED → RUNNING is one atomic SQL write: a cancel that lands in
        // between reads can no longer be clobbered, and a row that is already
        // CANCELLED is left alone.
        if (!history.claim(id, System.currentTimeMillis())) return Result.success()
        val entry = loaded
        latest.set(DownloadProgress(entry.progressBytes, entry.progressTotal, 0.0))

        // A previous attempt's "retrying…" notice is stale the moment the new
        // run announces itself with a progress notification.
        DownloadNotifications.clearTerminal(applicationContext, id)

        val scratch = TempFiles.dir(applicationContext)
        scratch.mkdirs()
        val prefix = Filenames.tempPrefix(id)

        try {
            setForeground(foregroundInfo(entry))
            val outcome = try {
                withProgressPump(entry) {
                    reconcilePending(entry) ?: runPipeline(entry, scratch)
                }
            } catch (exc: CancellationException) {
                throw exc
            } catch (exc: Exception) {
                PipelineOutcome.Failed(
                    message = DownloadErrors.textFor(exc.message),
                    raw = exc.message,
                    network = false,
                )
            }

            return when (outcome) {
                is PipelineOutcome.Completed -> {
                    postTerminal(entry.id, DownloadStatus.COMPLETED) { notifyCompleted(entry, outcome) }
                    Result.success()
                }

                PipelineOutcome.Cancelled -> {
                    markCancelled(id)
                    Result.success()
                }

                is PipelineOutcome.Failed -> finishFailed(entry, outcome)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                // A deletion racing cancellation must not leave newly written files.
                val stored = history.getById(id)
                cleanupDownloadFiles(scratch, prefix, stored?.status, entry.signature.any { it.formatId == DIRECT_FORMAT_ID })
            }
        }
    }

    // ------------------------------------------------------------ pipeline

    private suspend fun runPipeline(entry: HistoryEntry, scratch: File): PipelineOutcome {
        val first = optionFrom(entry)
        val (option, files) = when (val attempt = downloadStreams(entry, first, scratch)) {
            is StreamsOutcome.Ok -> first to attempt.files
            StreamsOutcome.Cancelled -> return PipelineOutcome.Cancelled
            is StreamsOutcome.Expired -> {
                when (val refreshed = refreshOption(entry)) {
                    is Refresh.Fresh ->
                        when (val second = downloadStreams(entry, refreshed.option, scratch)) {
                            is StreamsOutcome.Ok -> refreshed.option to second.files
                            StreamsOutcome.Cancelled -> return PipelineOutcome.Cancelled
                            is StreamsOutcome.Expired -> return PipelineOutcome.Failed(
                                DownloadErrors.textFor(second.raw), second.raw, network = false,
                            )
                            is StreamsOutcome.Failed -> return PipelineOutcome.Failed(
                                second.message, second.raw, second.network,
                            )
                        }

                    Refresh.NoMatch -> return PipelineOutcome.Failed(
                        "The download link expired and the fresh link doesn't offer " +
                            "this download any more.",
                        attempt.raw,
                        network = false,
                    )

                    is Refresh.ResolveFailed -> return PipelineOutcome.Failed(
                        refreshed.message, refreshed.raw, network = refreshed.network,
                    )
                }
            }
            is StreamsOutcome.Failed -> return PipelineOutcome.Failed(
                attempt.message, attempt.raw, attempt.network,
            )
        }

        // "Merging…" only when a merge will really run; a single stream in the
        // right container is simply kept as it arrived.
        val willMerge = option.container != "zip" && (files.size > 1 ||
            (files.size == 1 && !sameContainer(files.first(), option.container))
        )
        setStage(if (willMerge) "Merging…" else "Checking file…")
        val artifact = when (
            val assembled = if (option.container == "zip") assembleZip(files, scratch, Filenames.tempPrefix(entry.id))
                else assemble(option, files, scratch, Filenames.tempPrefix(entry.id))
        ) {
            is AssembleOutcome.Ok -> assembled.file
            AssembleOutcome.Cancelled -> return PipelineOutcome.Cancelled
            is AssembleOutcome.Failed -> return PipelineOutcome.Failed(
                assembled.message, assembled.raw, network = false,
            )
        }

        setStage("Checking file…")
        verifyDownload(artifact, files, option, entry.sizeBytes)?.let { problem ->
            // Verification failure must not leave a completed checkpoint that
            // would serve the same rejected local bytes on the next Retry.
            withContext(NonCancellable + Dispatchers.IO) { discardRejectedFile(artifact) }
            return PipelineOutcome.Failed(problem.message, problem.raw, network = false)
        }

        setStage("Saving…")
        val name = Filenames.displayName(entry.title, option.label, option.container)
        val mime = MimeTypes.forContainer(option.container, audio = option.kind == QualityKind.AUDIO)
        // Publish with write-ahead pendingUri persistence so cancellation,
        // deletion, and process death cannot leave untracked gallery files.
        return withContext(NonCancellable + Dispatchers.IO) {
            PublishCoordinator.publishAtomically(
                entry = entry,
                artifact = artifact,
                displayName = name,
                mime = mime,
                mediaType = DownloadPlan.mediaType(option.kind, entry.mediaType),
                store = MediaStorePublisher.asStore(applicationContext),
                history = graph.history,
            ).toPipelineOutcome()
        }
    }

    private suspend fun reconcilePending(entry: HistoryEntry): PipelineOutcome? {
        if (entry.pendingUri == null) return null
        val mime = MimeTypes.forContainer(entry.container, audio = entry.kind == QualityKind.AUDIO)
        return withContext(NonCancellable + Dispatchers.IO) {
            PublishCoordinator.reconcilePending(
                entry = entry,
                mime = mime,
                store = MediaStorePublisher.asStore(applicationContext),
                history = graph.history,
            )?.toPipelineOutcome()
        }
    }

    private fun PublishCoordinator.Outcome.toPipelineOutcome(): PipelineOutcome = when (this) {
        is PublishCoordinator.Outcome.Completed -> PipelineOutcome.Completed(uri, name, mime, size)
        PublishCoordinator.Outcome.Cancelled -> PipelineOutcome.Cancelled
        is PublishCoordinator.Outcome.Failed -> PipelineOutcome.Failed(message, raw, network = false)
    }

    private suspend fun assembleZip(files: List<File>, scratch: File, prefix: String): AssembleOutcome =
        withContext(Dispatchers.IO) {
            val output = File(scratch, "${prefix}_bulk.zip")
            try {
                BulkArchive.write(files, output) { ensureActive() }
                AssembleOutcome.Ok(output)
            } catch (cancelled: CancellationException) {
                output.delete()
                throw cancelled
            } catch (invalid: BulkArchive.InvalidMember) {
                discardRejectedFile(invalid.file)
                AssembleOutcome.Failed("An attachment wasn't valid media.", invalid.message)
            } catch (exc: Exception) {
                output.delete()
                AssembleOutcome.Failed("The media was downloaded but couldn't be assembled (ZIP creation failed).", exc.message)
            }
        }

    // ------------------------------------------------------------ streams

    private sealed interface StreamsOutcome {
        data class Ok(val files: List<File>) : StreamsOutcome
        data object Cancelled : StreamsOutcome
        data class Expired(val raw: String) : StreamsOutcome
        data class Failed(val message: String, val raw: String?, val network: Boolean) : StreamsOutcome
    }

    private sealed interface StreamResult {
        data class Ok(val file: File) : StreamResult
        data object Cancelled : StreamResult
        data class Expired(val raw: String) : StreamResult
        data class Failed(val message: String, val raw: String?, val network: Boolean) : StreamResult
    }

    private suspend fun downloadStreams(
        entry: HistoryEntry,
        option: QualityOption,
        scratch: File,
    ): StreamsOutcome {
        val prefix = Filenames.tempPrefix(entry.id)
        val progress = StreamProgress(option.streams.map { it.sizeBytes ?: 0L }) { latest.set(it) }
        stage.set(if (option.streams.size > 1) "Downloading video and audio…" else "Downloading…")
        val permits = Semaphore(2)
        return try {
            val files = coroutineScope {
                option.streams.mapIndexed { index, stream ->
                    async {
                        permits.withPermit {
                            val audioOnly = stream.vcodec == "none" && stream.acodec != "none"
                            val stem = when {
                                option.streams.size == 1 && option.kind == QualityKind.FILE -> "${prefix}_file"
                                audioOnly -> "${prefix}_${index}_a"
                                else -> "${prefix}_${index}_v"
                            }
                            when (val result = fetchStream(entry, stream, scratch, stem) { progress.update(index, it) }) {
                                is StreamResult.Ok -> {
                                    progress.complete(index, result.file.length())
                                    result.file
                                }
                                else -> throw StreamStopped(result)
                            }
                        }
                    }
                }.awaitAll() // Preserve the input order for FFmpeg stream maps.
            }
            StreamsOutcome.Ok(files)
        } catch (stopped: StreamStopped) {
            when (val result = stopped.result) {
                StreamResult.Cancelled -> StreamsOutcome.Cancelled
                is StreamResult.Expired -> StreamsOutcome.Expired(result.raw)
                is StreamResult.Failed -> StreamsOutcome.Failed(result.message, result.raw, result.network)
                is StreamResult.Ok -> error("A successful stream cannot stop its siblings")
            }
        }
    }

    private class StreamStopped(val result: StreamResult) : Exception()

    private suspend fun fetchStream(
        entry: HistoryEntry,
        stream: StreamRef,
        scratch: File,
        stem: String,
        onProgress: (DownloadProgress) -> Unit,
    ): StreamResult {
        // A probed direct file is plain bytes at a URL: fetch it ourselves so
        // an HTML sign-in page can never pass for media (magic bytes are
        // checked before saving).
        if (stream.formatId == DIRECT_FORMAT_ID) {
            return downloadDirect(stream, File(scratch, "$stem.${stream.ext.ifEmpty { "bin" }}"), onProgress)
        }
        val hook = DownloadHook(onProgress)
        activeHooks.add(hook)
        return try {
            withDownloadCancellation(hook::requestCancel) {
                when (val outcome = graph.engine.download(
                    entry.sourceUrl, stream.formatId, scratch, stem, hook,
                )) {
                    is EngineDownload.Ok -> StreamResult.Ok(outcome.file)
                    EngineDownload.Cancelled -> StreamResult.Cancelled
                    is EngineDownload.Failed -> classifyEngineFailure(outcome.message)
                }
            }
        } finally {
            activeHooks.remove(hook)
        }
    }

    private fun classifyEngineFailure(raw: String): StreamResult =
        if (DownloadErrors.isExpiredLink(raw)) {
            StreamResult.Expired(raw)
        } else {
            StreamResult.Failed(
                DownloadErrors.textFor(raw), raw, DownloadErrors.isNetworkProblem(raw),
            )
        }

    private suspend fun downloadDirect(
        stream: StreamRef, dest: File, onProgress: (DownloadProgress) -> Unit,
    ): StreamResult =
        withContext(Dispatchers.IO) {
            try {
                DirectDownloader(graph.http, onRetry = { _, wait ->
                    setStage("Retrying in ${(wait + 999) / 1000} seconds…")
                }).download(stream.url, dest) {
                    if (!DownloadStages.isTransfer(stage.get())) setStage("Resuming download…")
                    onProgress(it)
                }
                StreamResult.Ok(dest)
            } catch (exc: IOException) {
                currentCoroutineContext().ensureActive()
                val raw = exc.message
                if (DownloadErrors.isExpiredLink(raw)) {
                    StreamResult.Expired(raw.orEmpty())
                } else {
                    StreamResult.Failed(DownloadErrors.textFor(raw), raw,
                        network = when (exc) {
                            is DownloadStorageException -> false
                            is DirectDownloader.HttpFailure -> exc.code in setOf(408, 429, 500, 502, 503, 504)
                            else -> true
                        })
                }
            }
        }

    // ------------------------------------------------------------ assemble

    private sealed interface AssembleOutcome {
        data class Ok(val file: File) : AssembleOutcome
        data object Cancelled : AssembleOutcome
        data class Failed(val message: String, val raw: String?) : AssembleOutcome
    }

    private suspend fun assemble(
        option: QualityOption,
        files: List<File>,
        scratch: File,
        prefix: String,
    ): AssembleOutcome {
        if (files.isEmpty()) {
            return AssembleOutcome.Failed("The download produced no files.", null)
        }
        val single = files.singleOrNull()
        if (single != null && sameContainer(single, option.container) && !(option.kind == QualityKind.AUDIO && option.container == "mp3")) {
            return AssembleOutcome.Ok(single)
        }

        val output = File(scratch, "${prefix}_merged.${option.container}")
        val args = mutableListOf("-y")
        files.forEach { args += listOf("-i", it.absolutePath) }
        args += DownloadPlan.streamMaps(option)
        if (option.kind == QualityKind.AUDIO && option.container == "mp3") {
            val bitrate = option.label.substringBefore(" ").toIntOrNull()
                ?.takeIf { it in listOf(96, 128, 192, 256, 320) } ?: 128
            args += listOf("-c:a", "libmp3lame", "-b:a", "${bitrate}k")
        } else {
            args += listOf("-c", "copy")
        }
        if (option.container.equals("mp4", ignoreCase = true)) {
            val audioCodec = option.streams.firstOrNull { it.acodec != "none" }?.acodec.orEmpty()
            if (audioCodec.isNotEmpty() && audioCodec != "unknown" &&
                !audioCodec.startsWith("aac") && !audioCodec.startsWith("mp4a")) {
                val copyCodec = args.indexOfLast { it == "-c" }
                if (copyCodec >= 0 && args.getOrNull(copyCodec + 1) == "copy") {
                    args.removeAt(copyCodec + 1)
                    args.removeAt(copyCodec)
                }
                args += listOf("-c:v", "copy", "-c:a", "aac")
            }
            args += listOf("-movflags", "+faststart")
        }
        args += output.absolutePath

        // Async so this session's id is known while ffmpeg runs: cancelling
        // can then cancel exactly this merge. The no-argument
        // FFmpegKit.cancel() would kill every concurrent download's merge.
        val finished = CompletableDeferred<Unit>()
        var started: FFmpegSession? = null
        try {
            withContext(Dispatchers.IO) {
                started = FFmpegKit.executeWithArgumentsAsync(args.toTypedArray()) {
                    finished.complete(Unit)
                }
            }
            val session = started ?: return AssembleOutcome.Failed(
                "The media was downloaded but couldn't be assembled (merge failed).",
                "ffmpeg couldn't be started.",
            )
            finished.await()
            val code = session.returnCode
            return when {
                ReturnCode.isSuccess(code) -> AssembleOutcome.Ok(output)
                ReturnCode.isCancel(code) -> AssembleOutcome.Cancelled
                else -> {
                    val codeText = code?.value?.toString() ?: "unknown"
                    val tail = session.output?.trim()?.takeLast(FFMPEG_TAIL_CHARS).orEmpty()
                    AssembleOutcome.Failed(
                        "The media was downloaded but couldn't be assembled (merge failed).",
                        "ffmpeg exited with code $codeText. $tail",
                    )
                }
            }
        } catch (exc: CancellationException) {
            // Cancellation can land while the session is starting (its value
            // is discarded by withContext) or while we await it — either way,
            // cancel exactly this session if one exists.
            started?.let { session -> cancelAndAwaitMerge(finished) { FFmpegKit.cancel(session.sessionId) } }
            throw exc
        }
    }

    private fun sameContainer(file: File, container: String): Boolean {
        val ext = file.extension.lowercase()
        return ext == container.lowercase() ||
            (container.equals("mp4", ignoreCase = true) && ext in setOf("m4v", "mov"))
    }

    // ------------------------------------------------------------ outcomes

    private sealed interface PipelineOutcome {
        data class Completed(
            val uri: String,
            val name: String,
            val mime: String,
            val size: Long,
        ) : PipelineOutcome

        data object Cancelled : PipelineOutcome

        data class Failed(
            val message: String,
            val raw: String?,
            val network: Boolean,
        ) : PipelineOutcome
    }

    private suspend fun finishFailed(entry: HistoryEntry, failure: PipelineOutcome.Failed): Result {
        val canRetry = failure.network && runAttemptCount < MAX_NETWORK_ATTEMPTS
        val now = System.currentTimeMillis()
        // The guarded write refuses to touch a row the user cancelled; when
        // that happens the cancel wins and the worker simply ends.
        val written = if (canRetry) {
            // The row says QUEUED again; WorkManager brings the work back
            // after a 30 s exponential backoff.
            graph.history.finish(entry.id, DownloadStatus.QUEUED, null, failure.raw, now)
        } else {
            graph.history.finish(entry.id, DownloadStatus.FAILED, failure.message, failure.raw, now)
        }
        if (!written) return Result.success()

        if (canRetry) {
            postTerminal(entry.id, DownloadStatus.QUEUED) {
                // No retry action here: the retry is already scheduled, and a
                // tap while the row is QUEUED would have nothing to do.
                notifyIfAllowed(
                    DownloadNotifications.terminalIdFor(entry.id),
                    DownloadNotifications.failed(
                        applicationContext, entry.id, entry.title,
                        "The connection dropped — retrying…",
                        retryAction = false,
                    ),
                )
            }
            return Result.retry()
        }
        postTerminal(entry.id, DownloadStatus.FAILED) {
            notifyIfAllowed(
                DownloadNotifications.terminalIdFor(entry.id),
                DownloadNotifications.failed(
                    applicationContext, entry.id, entry.title, failure.message,
                ),
            )
        }
        return Result.failure()
    }

    private suspend fun postTerminal(id: String, status: DownloadStatus, post: () -> Unit) {
        DownloadNotifications.postTerminalIfCurrent({ graph.history.getById(id)?.status == status }) {
            runCatching { post() }
        }
    }

    /** Cancelled by the engine hook — only a still-active row is flipped. */
    private suspend fun markCancelled(id: String) {
        withContext(NonCancellable) {
            graph.history.cancelIfActive(id, System.currentTimeMillis())
        }
    }

    private fun notifyCompleted(entry: HistoryEntry, done: PipelineOutcome.Completed) {
        runCatching {
            notifyIfAllowed(
                // A distinct id from the foreground one: WorkManager cancels
                // the foreground notification when the work ends, and the
                // "saved" notification must survive that.
                DownloadNotifications.terminalIdFor(entry.id),
                DownloadNotifications.completed(
                    applicationContext, entry.id, entry.title,
                    "Saved to your media library as ${done.name}",
                    done.uri, done.mime,
                ),
            )
        }
    }

    // ------------------------------------------------------------ progress

    private suspend fun withProgressPump(
        entry: HistoryEntry,
        body: suspend () -> PipelineOutcome,
    ): PipelineOutcome = coroutineScope {
        val saved = SavedProgress(entry.progressBytes, entry.progressTotal) { bytes, total ->
            graph.history.saveProgress(entry.id, bytes, total)
        }
        val pump = launch {
            while (isActive) {
                pushProgress(entry, saved)
                delay(PROGRESS_PUMP_MS)
            }
        }
        try {
            body()
        } finally {
            withContext(NonCancellable) {
                pump.cancelAndJoin()
                val progress = latest.get()
                if (DownloadStages.isTransfer(stage.get()) && progress.downloadedBytes > 0) {
                    saved.update(progress)
                }
            }
            stage.set(null)
        }
    }

    private fun setStage(label: String) {
        stage.set(label)
        if (!DownloadStages.isTransfer(label)) latest.set(DownloadProgress(0, 0, 0.0))
    }

    private suspend fun pushProgress(entry: HistoryEntry, saved: SavedProgress) {
        val stageText = stage.get() ?: return
        val progress = DownloadStages.progressFor(stageText, latest.get())
        if (DownloadStages.isTransfer(stageText) && progress.downloadedBytes > 0) {
            saved.update(progress)
        }
        setProgress(
            workDataOf(
                KEY_STAGE to stageText,
                KEY_BYTES to progress.downloadedBytes,
                KEY_TOTAL to progress.totalBytes,
                KEY_SPEED to progress.speedBytesPerSecond.toLong(),
            )
        )
        runCatching {
            notifyIfAllowed(
                DownloadNotifications.idFor(entry.id),
                DownloadNotifications.progress(
                    applicationContext, entry.id, entry.title, stageText, progress,
                ),
            )
        }
    }

    private fun notifyIfAllowed(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        try {
            NotificationManagerCompat.from(applicationContext).notify(id, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked between the check and the notification.
        }
    }

    private fun foregroundInfo(entry: HistoryEntry): ForegroundInfo =
        ForegroundInfo(
            DownloadNotifications.idFor(entry.id),
            DownloadNotifications.progress(
                applicationContext, entry.id, entry.title,
                "Starting…", DownloadProgress(0L, 0L, 0.0),
            ),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )

    // ------------------------------------------------------------ helpers

    private fun optionFrom(entry: HistoryEntry): QualityOption = QualityOption(
        id = entry.id,
        label = entry.optionLabel,
        kind = entry.kind,
        container = entry.container,
        streams = entry.signature,
        needsMerge = entry.signature.size > 1,
        sizeBytes = entry.sizeBytes,
    )

    /** How a download-time re-resolve turned out. */
    private sealed interface Refresh {
        data class Fresh(val option: QualityOption) : Refresh

        /** The link opened again, but nothing matched the recorded signature. */
        data object NoMatch : Refresh

        /** The link itself couldn't be opened again. */
        data class ResolveFailed(val message: String, val raw: String?, val network: Boolean) : Refresh
    }

    private suspend fun refreshOption(entry: HistoryEntry): Refresh {
        val outcome = graph.repository.analyze(entry.sourceUrl)
        if (outcome is ResolveOutcome.Failed) {
            return Refresh.ResolveFailed(
                message = outcome.message,
                raw = outcome.raw,
                network = DownloadErrors.isNetworkProblem(outcome.raw),
            )
        }
        val info = (outcome as? ResolveOutcome.Success)?.info
            ?: return Refresh.ResolveFailed(
                "The link couldn't be opened again.", null, network = false,
            )
        if (entry.kind == QualityKind.AUDIO && entry.container == "mp3" &&
            entry.signature.all { it.formatId == DIRECT_FORMAT_ID } && info.mediaType == com.fetchly.app.domain.model.MediaType.AUDIO) {
            val streams = info.options.firstOrNull()?.streams ?: return Refresh.NoMatch
            return Refresh.Fresh(optionFrom(entry).copy(streams = streams))
        }
        val fresh = OptionMatcher.match(entry.signature, (info.options + info.items.flatMap { it.options }).filter {
            it.container.equals(entry.container, true) &&
                (entry.kind != QualityKind.AUDIO || it.label == entry.optionLabel)
        })
            ?: return Refresh.NoMatch
        return Refresh.Fresh(fresh)
    }

    /**
     * Called only on real cancellation — never on a normal finish. The ffmpeg
     * session is cancelled where it is awaited (assemble), because only that
     * code knows this download's own session id.
     */
    private fun cancelActiveWork() {
        activeHooks.forEach { it.requestCancel() }
    }

    companion object {
        const val KEY_DOWNLOAD_ID = "download_id"
        const val KEY_STAGE = "stage"
        const val KEY_BYTES = "bytes"
        const val KEY_TOTAL = "total"
        const val KEY_SPEED = "speed"

        private const val DIRECT_FORMAT_ID = "direct"
        private const val PROGRESS_PUMP_MS = 500L

        /** Two retries after the first attempt, then the failure is final. */
        private const val MAX_NETWORK_ATTEMPTS = 2
        private const val FFMPEG_TAIL_CHARS = 400
    }
}

/** Keep the per-download run gate until native writes have stopped, even on cancellation. */
internal suspend fun cancelAndAwaitMerge(finished: Deferred<Unit>, cancel: () -> Unit) {
    withContext(NonCancellable) {
        runCatching { cancel() }
        withTimeoutOrNull(5_000L) { finished.await() }
    }
}

internal fun discardRejectedFile(file: File) {
    file.delete()
    HttpDownloadState.clear(file)
}

/** Keep engine parts for pause/resume, and only usable HTTP checkpoint pairs for direct retries. */
internal fun cleanupDownloadFiles(dir: File, prefix: String, status: DownloadStatus?, direct: Boolean) {
    if (status == null || status == DownloadStatus.COMPLETED) {
        TempFiles.deleteFor(dir, prefix)
        return
    }
    if (DownloadPlan.retainPartial(status, false)) return
    if (!direct) {
        TempFiles.deleteFor(dir, prefix)
        return
    }
    val files = dir.listFiles { file -> file.name.startsWith(prefix + "_") } ?: return
    val keep = mutableSetOf<File>()
    for (file in files) {
        val state = HttpDownloadState.sidecar(file)
        if (!file.isFile || state.length() !in 1..16_384) continue
        // HTTP identity is revalidated by HttpDownloadState.open on the next request.
        val usable = runCatching {
            val json = JSONObject(state.readText())
            val offsets = json.getJSONArray("offsets")
            val total = file.length()
            val count = offsets.length()
            val etag = json.getString("etag")
            json.getInt("version") == 1 && total > 0 && total == json.getLong("total") &&
                json.getString("source").isNotBlank() && json.getString("resolved").isNotBlank() &&
                etag.startsWith('"') && etag.endsWith('"') && count == DirectDownloader.rangeCount(total) &&
                (0 until count).all { i ->
                    offsets.getLong(i) in 0..(total * (i + 1) / count - total * i / count)
                } && (0 until count).any { offsets.getLong(it) > 0 }
        }.getOrDefault(false)
        if (usable) {
            keep += file
            keep += state
        }
    }
    files.filterNot { it in keep }.forEach { runCatching { it.deleteRecursively() } }
}

private const val SHORT_FILE_PERCENT = 95L

// ------------------------------------------------------------ verify

internal data class VerifyProblem(val message: String, val raw: String?)

/**
 * The last line of defense against a lie: what arrived must exist, be
 * non-empty, carry the magic bytes of the container the user picked, and
 * for a byte-for-byte download with an exact size, be at least 95% of it.
 */
internal fun verifyDownload(
    file: File, inputs: List<File>, option: QualityOption, originalSize: Long?,
): VerifyProblem? {
    if (!file.isFile) {
        return VerifyProblem("The download finished but the file is missing.", file.absolutePath)
    }
    if (file.length() <= 0L) {
        return VerifyProblem("The download finished but the file is empty.", file.absolutePath)
    }
    if (!MediaSniffer.matches(file, option.container)) {
        return VerifyProblem(
            "What arrived wasn't ${option.container.uppercase()} media — " +
                "the link probably served a web page.",
            "magic bytes do not match container ${option.container}",
        )
    }
    // FFmpeg and ZIP outputs have a new container or encoding and a different size.
    val expected = (option.sizeBytes ?: originalSize).takeIf {
        file == inputs.singleOrNull() && option.streams.singleOrNull()?.sizeIsEstimate == false
    }
    if (expected != null && expected > 0L && file.length().toDouble() / expected < SHORT_FILE_PERCENT / 100.0) {
        return VerifyProblem(
            "The download stopped early (" +
                "${FormatSize.format(file.length()).orEmpty()} of " +
                "${FormatSize.format(expected).orEmpty()}).",
            "short file: ${file.length()} bytes is below $SHORT_FILE_PERCENT% of $expected",
        )
    }
    return null
}

/** Used serially by the pump and, once it has joined, by its final flush. */
internal class SavedProgress(
    private var bytes: Long,
    private var total: Long,
    private val save: suspend (Long, Long) -> Unit,
) {
    suspend fun update(progress: DownloadProgress) {
        if (progress.downloadedBytes == bytes && progress.totalBytes == total) return
        save(progress.downloadedBytes, progress.totalBytes)
        bytes = progress.downloadedBytes
        total = progress.totalBytes
    }
}
