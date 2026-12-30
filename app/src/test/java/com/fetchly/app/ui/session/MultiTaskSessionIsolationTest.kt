package com.fetchly.app.ui.session

import com.fetchly.app.ActivitySessionViewModel
import com.fetchly.app.MainDispatcherRule
import com.fetchly.app.data.AppGraph
import com.fetchly.app.data.download.DownloadCommands
import com.fetchly.app.data.download.EnqueueReceipt
import com.fetchly.app.data.repository.MediaRepository
import com.fetchly.app.data.repository.ResolveOutcome
import com.fetchly.app.domain.model.DefaultQuality
import com.fetchly.app.domain.model.MediaInfo
import com.fetchly.app.domain.model.MediaType
import com.fetchly.app.domain.model.Platform
import com.fetchly.app.domain.model.QualityKind
import com.fetchly.app.domain.model.QualityOption
import com.fetchly.app.domain.model.StreamRef
import com.fetchly.app.domain.resolve.ResolveUrlUseCase
import com.fetchly.app.domain.session.IncomingLinks
import com.fetchly.app.domain.session.ResolveSession
import com.fetchly.app.ui.batch.BatchViewModel
import com.fetchly.app.ui.home.HomeViewModel
import com.fetchly.app.ui.result.ResultViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MultiTaskSessionIsolationTest {

    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    private fun syntheticMedia(id: String, url: String) = MediaInfo(
        title = "Synthetic $id",
        uploader = "Tester",
        sourceUrl = url,
        platform = Platform.DIRECT,
        mediaType = MediaType.VIDEO,
        thumbnailUrl = null,
        durationSeconds = 12,
        options = listOf(
            QualityOption(
                id = "opt-$id",
                label = "720p",
                kind = QualityKind.VIDEO,
                container = "mp4",
                streams = listOf(
                    StreamRef(
                        formatId = "direct",
                        url = url,
                        ext = "mp4",
                        vcodec = "h264",
                        acodec = "aac",
                        height = 720,
                        abr = 128,
                        sizeBytes = 1024L,
                        protocol = "https",
                        sizeIsEstimate = false,
                    ),
                ),
                needsMerge = false,
                sizeBytes = 1024L,
            ),
        ),
    )

    private class NoopCommands : DownloadCommands {
        override suspend fun enqueue(media: MediaInfo, option: QualityOption): String = "noop"
        override suspend fun enqueueWithReceipt(media: MediaInfo, option: QualityOption): EnqueueReceipt =
            EnqueueReceipt("noop")
        override suspend fun cancel(id: String): Boolean = false
        override suspend fun pause(id: String): Boolean = false
        override suspend fun retry(id: String): Boolean = false
        override suspend fun delete(id: String, deleteFile: Boolean): Boolean = false
    }

    @Test
    fun `shared process-wide session reproduces multi-task result clear and incoming-link theft`() =
        runTest(mainDispatcher.dispatcher) {
            val urlA = "https://example.invalid/task-a.mp4"
            val urlB = "https://example.invalid/task-b.mp4"
            val repo = object : MediaRepository {
                override suspend fun analyze(url: String, onStage: (String) -> Unit): ResolveOutcome =
                    if (url == urlA) ResolveOutcome.Success(syntheticMedia("A", urlA))
                    else ResolveOutcome.Failed("Simulated failure", "fail")
            }
            val resolver = ResolveUrlUseCase(repo)
            val sharedSession = ResolveSession()
            val sharedIncoming = IncomingLinks()

            val homeA = HomeViewModel(resolver, sharedSession, sharedIncoming)
            val homeB = HomeViewModel(resolver, sharedSession, sharedIncoming)
            runCurrent()

            // Task A resolves Link A.
            homeA.onInputChange(urlA)
            homeA.fetch()
            advanceUntilIdle()
            assertEquals("Synthetic A", sharedSession.info.value?.title)

            // Task B receives a VIEW link via the shared singleton: Task A steals it first.
            sharedIncoming.share(urlB)
            advanceUntilIdle()
            assertEquals(urlB, homeA.state.value.input)
            assertEquals("", homeB.state.value.input)

            // Task B fetches Link B and fails: sharedSession.info becomes null, which pops Task A's Result.
            homeB.onInputChange(urlB)
            homeB.fetch()
            advanceUntilIdle()
            assertNull(sharedSession.info.value)
        }

    @Test
    fun `isolated activity sessions preserve task A resolved media when task B fails or resolves another link`() =
        runTest(mainDispatcher.dispatcher) {
            val urlA = "https://example.invalid/task-a.mp4"
            val urlB = "https://example.invalid/task-b.mp4"
            val urlC = "https://example.invalid/task-c.mp4"
            val repo = object : MediaRepository {
                override suspend fun analyze(url: String, onStage: (String) -> Unit): ResolveOutcome = when (url) {
                    urlA -> ResolveOutcome.Success(syntheticMedia("A", urlA))
                    urlC -> ResolveOutcome.Success(syntheticMedia("C", urlC))
                    else -> ResolveOutcome.Failed("Simulated failure", "fail")
                }
            }
            val resolver = ResolveUrlUseCase(repo)

            val taskA = ActivitySessionViewModel()
            val taskB = ActivitySessionViewModel()

            val homeA = HomeViewModel(resolver, taskA.session, taskA.incoming)
            val homeB = HomeViewModel(resolver, taskB.session, taskB.incoming)

            // Task A resolves Link A and opens Result A.
            homeA.onInputChange(urlA)
            homeA.fetch()
            advanceUntilIdle()
            val resultA = ResultViewModel(taskA.session, flowOf(DefaultQuality.BEST), NoopCommands())
            advanceUntilIdle()
            assertEquals("Synthetic A", taskA.session.info.value?.title)
            assertEquals("opt-A", resultA.state.value.selectedId)

            // Task B starts a failing fetch: Task A's session and Result stay intact.
            homeB.onInputChange(urlB)
            homeB.fetch()
            advanceUntilIdle()
            assertNotNull(homeB.state.value.error)
            assertNull(taskB.session.info.value)
            assertEquals("Synthetic A", taskA.session.info.value?.title)
            assertEquals("opt-A", resultA.state.value.selectedId)

            // Task B then resolves Link C: Task A still holds A, Task B holds C.
            homeB.onInputChange(urlC)
            homeB.fetch()
            advanceUntilIdle()
            assertEquals("Synthetic A", taskA.session.info.value?.title)
            assertEquals("Synthetic C", taskB.session.info.value?.title)
        }

    @Test
    fun `isolated activity sessions deliver synthetic VIEW link only to target task without cancelling other task fetch`() =
        runTest(mainDispatcher.dispatcher) {
            val urlA = "https://example.invalid/in-flight-a.mp4"
            val urlB = "https://example.invalid/view-b.mp4"
            val gateA = CompletableDeferred<ResolveOutcome>()
            val repo = object : MediaRepository {
                override suspend fun analyze(url: String, onStage: (String) -> Unit): ResolveOutcome =
                    if (url == urlA) gateA.await() else ResolveOutcome.Success(syntheticMedia("B", urlB))
            }
            val resolver = ResolveUrlUseCase(repo)

            val taskA = ActivitySessionViewModel()
            val taskB = ActivitySessionViewModel()
            val homeA = HomeViewModel(resolver, taskA.session, taskA.incoming)
            val homeB = HomeViewModel(resolver, taskB.session, taskB.incoming)
            runCurrent()

            // Task A has an in-flight fetch.
            homeA.onInputChange(urlA)
            homeA.fetch()
            runCurrent()
            assertTrue(homeA.state.value.analyzing)

            // Synthetic ACTION_VIEW intent lands in Task B.
            taskB.incoming.share(urlB)
            advanceUntilIdle()

            // Only Task B receives urlB; Task A stays analyzing urlA undisturbed.
            assertEquals(urlB, homeB.state.value.input)
            assertEquals(urlA, homeA.state.value.input)
            assertTrue(homeA.state.value.analyzing)

            // Task A finishes cleanly.
            gateA.complete(ResolveOutcome.Success(syntheticMedia("A", urlA)))
            advanceUntilIdle()
            assertFalse(homeA.state.value.analyzing)
            assertEquals("Synthetic A", taskA.session.info.value?.title)
        }

    @Test
    fun `isolated activity sessions keep batch handoff separate per task`() =
        runTest(mainDispatcher.dispatcher) {
            val repo = object : MediaRepository {
                override suspend fun analyze(url: String, onStage: (String) -> Unit): ResolveOutcome =
                    ResolveOutcome.Failed("unused", null)
            }
            val resolver = ResolveUrlUseCase(repo)
            val taskA = ActivitySessionViewModel()
            val taskB = ActivitySessionViewModel()

            taskA.session.holdBatchInput("https://example.invalid/a1.mp4\nhttps://example.invalid/a2.mp4")
            taskB.session.holdBatchInput("https://example.invalid/b1.mp4\nhttps://example.invalid/b2.mp4")

            val batchA = BatchViewModel(resolver, taskA.session, NoopCommands())
            val batchB = BatchViewModel(resolver, taskB.session, NoopCommands())

            assertEquals("https://example.invalid/a1.mp4\nhttps://example.invalid/a2.mp4", batchA.state.value.input)
            assertEquals("https://example.invalid/b1.mp4\nhttps://example.invalid/b2.mp4", batchB.state.value.input)
        }

    @Test
    fun `activity session restores pending link after process death without double-delivering across rotation`() {
        val retained = ActivitySessionViewModel()
        val link = "https://example.invalid/view-1"
        retained.incoming.share(link)

        // Configuration change: retained ViewModel still holds the link -> must not re-share.
        assertFalse(retained.shouldRestorePendingLink(link))
        assertEquals(1L, retained.incoming.pending.value?.id)

        // Process death: fresh ViewModel has empty incoming -> must restore saved link.
        val recreated = ActivitySessionViewModel()
        assertTrue(recreated.shouldRestorePendingLink(link))
        assertFalse(recreated.shouldRestorePendingLink(null))
        assertFalse(recreated.shouldRestorePendingLink("   "))
    }

    @Test
    fun `AppGraph does not expose process-wide ResolveSession or IncomingLinks singletons`() {
        val fieldTypes = AppGraph::class.java.declaredFields.map { it.type }
        assertFalse(ResolveSession::class.java in fieldTypes)
        assertFalse(IncomingLinks::class.java in fieldTypes)
    }
}
