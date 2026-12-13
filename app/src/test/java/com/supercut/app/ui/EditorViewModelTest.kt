package com.supercut.app.ui

import android.net.Uri
import app.cash.turbine.test
import com.supercut.app.edl.TimeRangeUs
import com.supercut.app.export.DeleteOutcome
import com.supercut.app.export.ExportCoordinator
import com.supercut.app.export.ExportMode
import com.supercut.app.export.ExportPhase
import com.supercut.app.export.ExportProgress
import com.supercut.app.export.ExportOutcome
import com.supercut.app.export.ExportTarget
import com.supercut.app.media.DirectoryPlaylist
import com.supercut.app.media.DirectoryScanner
import com.supercut.app.media.DirectoryVideoEntry
import com.supercut.app.media.MetadataReader
import com.supercut.app.media.PlayerBridge
import com.supercut.app.media.VideoMetadata
import com.supercut.app.session.SessionRepository
import com.supercut.app.session.SessionSnapshot
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var metadataReader: MetadataReader
    private lateinit var directoryScanner: DirectoryScanner
    private lateinit var sessionRepository: SessionRepository
    private lateinit var exportCoordinator: ExportCoordinator
    private lateinit var playerBridge: PlayerBridge
    private lateinit var viewModel: EditorViewModel

    private val video1 = VideoMetadata(
        uriString = "content://test/1",
        displayName = "clip1.mp4",
        durationUs = 10_000_000L,
        width = 1920,
        height = 1080,
        rotationDegrees = 0,
        mimeType = "video/mp4",
        hasVideoTrack = true,
        hasAudioTrack = true,
        frameRate = 30f,
        isHdr = false,
        sizeBytes = 50_000_000L
    )

    private val video2 = video1.copy(
        uriString = "content://test/2",
        displayName = "clip2.mp4",
        durationUs = 20_000_000L
    )

    private val playlist = DirectoryPlaylist(
        entries = listOf(
            DirectoryVideoEntry("content://test/1", "clip1.mp4"),
            DirectoryVideoEntry("content://test/2", "clip2.mp4")
        ),
        currentIndex = 0
    )

    @BeforeEach
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val s = firstArg<String>()
            mockk<Uri> {
                every { this@mockk.toString() } returns s
            }
        }

        metadataReader = mockk()
        directoryScanner = mockk()
        sessionRepository = mockk(relaxed = true)
        exportCoordinator = mockk()
        playerBridge = mockk(relaxed = true)

        every { sessionRepository.load() } returns null

        viewModel = EditorViewModel(
            metadataReader = metadataReader,
            directoryScanner = directoryScanner,
            sessionRepository = sessionRepository,
            exportCoordinator = exportCoordinator,
            playerBridge = playerBridge,
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Uri::class)
    }

    @Test
    fun `next and previous navigation switches videos cleanly when no cuts exist`() = runTest(testDispatcher) {
        coEvery { metadataReader.read(match { it.toString() == "content://test/1" }) } returns Result.success(video1)
        coEvery { metadataReader.read(match { it.toString() == "content://test/2" }) } returns Result.success(video2)
        coEvery { directoryScanner.scanSiblings(any(), any()) } returns playlist

        viewModel.uiState.test {
            val initial = awaitItem()
            assertNull(initial.video)

            viewModel.onEvent(EditorEvent.OpenVideo("content://test/1"))
            advanceUntilIdle()

            val loaded1 = expectMostRecentItem()
            assertEquals("clip1.mp4", loaded1.video?.displayName)
            assertFalse(loaded1.canNavigatePrevious)
            assertTrue(loaded1.canNavigateNext)
            assertEquals("1 / 2", loaded1.directoryPositionLabel)

            // Navigate Next
            viewModel.onEvent(EditorEvent.NavigateNextVideo)
            advanceUntilIdle()

            val loaded2 = expectMostRecentItem()
            assertEquals("clip2.mp4", loaded2.video?.displayName)
            assertTrue(loaded2.canNavigatePrevious)
            assertFalse(loaded2.canNavigateNext)
            assertEquals("2 / 2", loaded2.directoryPositionLabel)

            // Navigate Previous
            viewModel.onEvent(EditorEvent.NavigatePreviousVideo)
            advanceUntilIdle()

            val backTo1 = expectMostRecentItem()
            assertEquals("clip1.mp4", backTo1.video?.displayName)
            verify { playerBridge.load("content://test/2") }
            verify { playerBridge.load("content://test/1") }
        }
    }

    @Test
    fun `navigating with unsaved cuts prompts confirmation before switching`() = runTest(testDispatcher) {
        coEvery { metadataReader.read(match { it.toString() == "content://test/1" }) } returns Result.success(video1)
        coEvery { metadataReader.read(match { it.toString() == "content://test/2" }) } returns Result.success(video2)
        coEvery { directoryScanner.scanSiblings(any(), any()) } returns playlist

        viewModel.onEvent(EditorEvent.OpenVideo("content://test/1"))
        advanceUntilIdle()

        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))
        assertEquals(1, viewModel.uiState.value.edl.normalizedCuts.size)

        viewModel.onEvent(EditorEvent.NavigateNextVideo)
        assertNotNull(viewModel.uiState.value.pendingNavigationTarget)
        assertEquals("clip1.mp4", viewModel.uiState.value.video?.displayName)

        viewModel.onEvent(EditorEvent.ConfirmDiscardAndNavigate)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.pendingNavigationTarget)
        assertEquals("clip2.mp4", viewModel.uiState.value.video?.displayName)
        assertTrue(viewModel.uiState.value.edl.normalizedCuts.isEmpty())
    }

    private val editedVideo = video1.copy(
        uriString = "content://test/1_edited",
        displayName = "clip1_edited.mp4",
        durationUs = 8_000_000L,
        sizeBytes = 40_000_000L
    )

    private fun stubExport(answer: (ExportTarget) -> ExportOutcome) {
        coEvery {
            exportCoordinator.export(any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            val onProgress = arg<(ExportProgress) -> Unit>(7)
            onProgress(ExportProgress(0.5f, ExportPhase.ENCODING))
            answer(arg(3))
        }
    }

    private fun openClip1() {
        coEvery { metadataReader.read(match { it.toString() == "content://test/1" }) } returns Result.success(video1)
        coEvery { metadataReader.read(match { it.toString() == "content://test/1_edited" }) } returns Result.success(editedVideo)
        coEvery { directoryScanner.scanSiblings(any(), any()) } returns playlist
        viewModel.onEvent(EditorEvent.OpenVideo("content://test/1"))
    }

    @Test
    fun `export button opens the replace or save-as-new dialog`() = runTest(testDispatcher) {
        openClip1()
        advanceUntilIdle()

        viewModel.onEvent(EditorEvent.RequestExport)

        val state = viewModel.uiState.value
        assertTrue(state.isExportDialogVisible)
        assertEquals("clip1_edited.mp4", state.editedFileName)
        assertTrue(state.canReplaceOriginal)
    }

    @Test
    fun `save as new uses the edited suffix and keeps editing the saved file`() = runTest(testDispatcher) {
        var seenTarget: ExportTarget? = null
        stubExport { target ->
            seenTarget = target
            ExportOutcome.Saved("content://test/1_edited", replacedSource = false)
        }
        openClip1()
        advanceUntilIdle()
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))

        viewModel.onEvent(EditorEvent.RequestExport)
        viewModel.onEvent(EditorEvent.ExportSaveAsNew)
        advanceUntilIdle()

        assertEquals(ExportTarget.NewSibling("clip1_edited.mp4"), seenTarget)
        val state = viewModel.uiState.value
        assertFalse(state.isExporting)
        assertFalse(state.isExportDialogVisible)
        assertEquals("clip1_edited.mp4", state.video?.displayName)
        assertEquals(8_000_000L, state.edl.durationUs)
        assertTrue(state.edl.normalizedCuts.isEmpty())
        assertEquals("Saved as clip1_edited.mp4. You can keep cutting.", state.statusMessage)

        // More cuts can be made straight away on the result.
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(0L, 500_000L)))
        assertEquals(1, viewModel.uiState.value.edl.normalizedCuts.size)
    }

    @Test
    fun `replace original releases the player then reloads the same file`() = runTest(testDispatcher) {
        var seenTarget: ExportTarget? = null
        stubExport { target ->
            seenTarget = target
            ExportOutcome.Saved("content://test/1", replacedSource = true)
        }
        openClip1()
        advanceUntilIdle()
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))

        viewModel.onEvent(EditorEvent.ExportReplaceOriginal)
        advanceUntilIdle()

        assertEquals(ExportTarget.ReplaceSource, seenTarget)
        verify { playerBridge.unload() }
        verify(exactly = 2) { playerBridge.load("content://test/1") }
        val state = viewModel.uiState.value
        assertTrue(state.edl.normalizedCuts.isEmpty())
        assertEquals("Replaced clip1.mp4. You can keep cutting.", state.statusMessage)
    }

    @Test
    fun `failed replace keeps the cuts and restores the player`() = runTest(testDispatcher) {
        stubExport { ExportOutcome.Failed("nope") }
        openClip1()
        advanceUntilIdle()
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))

        viewModel.onEvent(EditorEvent.ExportReplaceOriginal)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("nope", state.errorMessage)
        assertEquals(1, state.edl.normalizedCuts.size)
        verify(exactly = 2) { playerBridge.load("content://test/1") }
    }

    @Test
    fun `replace is refused for non-mp4 sources`() = runTest(testDispatcher) {
        coEvery { metadataReader.read(any()) } returns Result.success(video1.copy(displayName = "clip1.mkv"))
        coEvery { directoryScanner.scanSiblings(any(), any()) } returns playlist
        viewModel.onEvent(EditorEvent.OpenVideo("content://test/1"))
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.canReplaceOriginal)
        assertEquals("clip1_edited.mp4", viewModel.uiState.value.editedFileName)
        viewModel.onEvent(EditorEvent.ExportReplaceOriginal)
        advanceUntilIdle()

        assertNotNull(viewModel.uiState.value.errorMessage)
        verify(exactly = 0) { playerBridge.unload() }
    }

    @Test
    fun `falls back to the file picker when the folder is not writable`() = runTest(testDispatcher) {
        stubExport { target ->
            when (target) {
                is ExportTarget.NewSibling -> ExportOutcome.NeedsPicker(target.displayName)
                else -> ExportOutcome.Saved("content://test/1_edited", replacedSource = false)
            }
        }
        openClip1()
        advanceUntilIdle()

        viewModel.onEvent(EditorEvent.ExportSaveAsNew)
        advanceUntilIdle()
        assertEquals("clip1_edited.mp4", viewModel.uiState.value.pendingExportPickerName)

        viewModel.onEvent(EditorEvent.ExportPickerLaunched)
        assertNull(viewModel.uiState.value.pendingExportPickerName)

        viewModel.onEvent(EditorEvent.StartExport("content://test/1_edited"))
        advanceUntilIdle()
        assertEquals("clip1_edited.mp4", viewModel.uiState.value.video?.displayName)
    }

    private fun TestScope.saveClip1AsNew() {
        stubExport { ExportOutcome.Saved("content://test/1_edited", replacedSource = false) }
        openClip1()
        advanceUntilIdle()
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))
        viewModel.onEvent(EditorEvent.ExportSaveAsNew)
    }

    @Test
    fun `save as new offers to delete the original and deletes it after confirmation`() = runTest(testDispatcher) {
        coEvery { exportCoordinator.deleteOriginal("content://test/1") } returns DeleteOutcome.Deleted
        saveClip1AsNew()
        advanceUntilIdle()

        val saved = viewModel.uiState.value
        assertEquals("clip1_edited.mp4", saved.video?.displayName)
        assertEquals(OriginalVideo("content://test/1", "clip1.mp4"), saved.originalAfterSave)
        assertTrue(saved.canDeleteOriginal)

        // The button only opens the confirmation; nothing is deleted yet.
        viewModel.onEvent(EditorEvent.RequestDeleteOriginal)
        assertTrue(viewModel.uiState.value.isDeleteOriginalDialogVisible)
        coVerify(exactly = 0) { exportCoordinator.deleteOriginal(any()) }

        viewModel.onEvent(EditorEvent.ConfirmDeleteOriginal)
        advanceUntilIdle()

        coVerify(exactly = 1) { exportCoordinator.deleteOriginal("content://test/1") }
        val state = viewModel.uiState.value
        assertNull(state.originalAfterSave)
        assertFalse(state.isDeleteOriginalDialogVisible)
        assertEquals("clip1_edited.mp4", state.video?.displayName)
        assertEquals("Deleted the original, clip1.mp4.", state.statusMessage)
    }

    @Test
    fun `cancelling the confirmation keeps the original`() = runTest(testDispatcher) {
        saveClip1AsNew()
        advanceUntilIdle()

        viewModel.onEvent(EditorEvent.RequestDeleteOriginal)
        viewModel.onEvent(EditorEvent.DismissDeleteOriginalDialog)
        advanceUntilIdle()

        coVerify(exactly = 0) { exportCoordinator.deleteOriginal(any()) }
        assertNotNull(viewModel.uiState.value.originalAfterSave)

        viewModel.onEvent(EditorEvent.KeepOriginal)
        assertNull(viewModel.uiState.value.originalAfterSave)
    }

    @Test
    fun `declined system prompt keeps the offer so it can be retried`() = runTest(testDispatcher) {
        coEvery { exportCoordinator.deleteOriginal(any()) } returns DeleteOutcome.Declined
        saveClip1AsNew()
        advanceUntilIdle()

        viewModel.onEvent(EditorEvent.RequestDeleteOriginal)
        viewModel.onEvent(EditorEvent.ConfirmDeleteOriginal)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("Kept the original, clip1.mp4.", state.statusMessage)
        assertNotNull(state.originalAfterSave)
        assertTrue(state.canDeleteOriginal)
    }

    @Test
    fun `shows the size estimate while cutting and the size change after saving`() = runTest(testDispatcher) {
        stubExport { ExportOutcome.Saved("content://test/1_edited", replacedSource = false) }
        openClip1()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.estimatedExportBytes)

        // Cutting 2 s of a 10 s, 50 MB video leaves about 40 MB.
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))
        assertEquals(40_000_000L, viewModel.uiState.value.estimatedExportBytes)
        viewModel.onEvent(EditorEvent.SetExportMode(ExportMode.PRECISE_REENCODE))
        assertNull(viewModel.uiState.value.estimatedExportBytes)

        viewModel.onEvent(EditorEvent.ExportSaveAsNew)
        advanceUntilIdle()
        assertEquals(ExportSizeChange(50_000_000L, 40_000_000L), viewModel.uiState.value.exportSizeChange)

        // Opening another video drops the comparison.
        coEvery { metadataReader.read(match { it.toString() == "content://test/2" }) } returns Result.success(video2)
        viewModel.onEvent(EditorEvent.OpenVideo("content://test/2"))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.exportSizeChange)
    }

    @Test
    fun `replace compares against the size from before the overwrite`() = runTest(testDispatcher) {
        stubExport { ExportOutcome.Saved("content://test/1", replacedSource = true) }
        openClip1()
        advanceUntilIdle()
        // After the overwrite the same URI reads back as the smaller file.
        coEvery { metadataReader.read(match { it.toString() == "content://test/1" }) } returns
            Result.success(video1.copy(sizeBytes = 30_000_000L, durationUs = 6_000_000L))
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 5_000_000L)))
        viewModel.onEvent(EditorEvent.ExportReplaceOriginal)
        advanceUntilIdle()

        assertEquals(ExportSizeChange(50_000_000L, 30_000_000L), viewModel.uiState.value.exportSizeChange)
    }

    @Test
    fun `no size comparison when a size is unknown`() = runTest(testDispatcher) {
        stubExport { ExportOutcome.Saved("content://test/1_edited", replacedSource = false) }
        openClip1()
        coEvery { metadataReader.read(match { it.toString() == "content://test/1_edited" }) } returns
            Result.success(editedVideo.copy(sizeBytes = null))
        advanceUntilIdle()
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))
        viewModel.onEvent(EditorEvent.ExportSaveAsNew)
        advanceUntilIdle()

        assertEquals("clip1_edited.mp4", viewModel.uiState.value.video?.displayName)
        assertNull(viewModel.uiState.value.exportSizeChange)
    }

    @Test
    fun `replace original offers no delete`() = runTest(testDispatcher) {
        stubExport { ExportOutcome.Saved("content://test/1", replacedSource = true) }
        openClip1()
        advanceUntilIdle()
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))
        viewModel.onEvent(EditorEvent.ExportReplaceOriginal)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.originalAfterSave)
        viewModel.onEvent(EditorEvent.RequestDeleteOriginal)
        viewModel.onEvent(EditorEvent.ConfirmDeleteOriginal)
        advanceUntilIdle()
        coVerify(exactly = 0) { exportCoordinator.deleteOriginal(any()) }
    }

    @Test
    fun `picked file with the original's name is not offered for deletion`() = runTest(testDispatcher) {
        // e.g. the user chose to overwrite a file called clip1.mp4 in the picker.
        coEvery { metadataReader.read(match { it.toString() == "content://picked/9" }) } returns
            Result.success(video1.copy(uriString = "content://picked/9", displayName = "CLIP1.mp4"))
        stubExport { ExportOutcome.Saved("content://picked/9", replacedSource = false) }
        openClip1()
        advanceUntilIdle()
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))
        viewModel.onEvent(EditorEvent.StartExport("content://picked/9"))
        advanceUntilIdle()

        assertEquals("content://picked/9", viewModel.uiState.value.video?.uriString)
        assertNull(viewModel.uiState.value.originalAfterSave)
    }

    @Test
    fun `opening another video drops the delete offer`() = runTest(testDispatcher) {
        coEvery { metadataReader.read(match { it.toString() == "content://test/2" }) } returns Result.success(video2)
        saveClip1AsNew()
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.originalAfterSave)

        viewModel.onEvent(EditorEvent.OpenVideo("content://test/2"))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.originalAfterSave)
    }

    @Test
    fun `choose location asks for the picker with the edited name`() = runTest(testDispatcher) {
        openClip1()
        advanceUntilIdle()

        viewModel.onEvent(EditorEvent.RequestExport)
        viewModel.onEvent(EditorEvent.ExportChooseLocation)

        val state = viewModel.uiState.value
        assertFalse(state.isExportDialogVisible)
        assertEquals("clip1_edited.mp4", state.pendingExportPickerName)
    }

    @Test
    fun `playback preview skips over cut ranges`() = runTest(testDispatcher) {
        openClip1()
        advanceUntilIdle()
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(9_000_000L, 10_000_000L)))

        viewModel.onPlayerPositionTick(positionUs = 1_200_000L, isPlaying = true)
        verify { playerBridge.seekExact(3_000_000L) }
        assertEquals(3_000_000L, viewModel.uiState.value.playheadUs)

        // A cut that runs to the end stops playback instead of seeking past the end.
        viewModel.onPlayerPositionTick(positionUs = 9_100_000L, isPlaying = true)
        verify { playerBridge.pause() }
        assertFalse(viewModel.uiState.value.isPlaying)
        assertEquals(9_000_000L, viewModel.uiState.value.playheadUs)
    }

    @Test
    fun `session restore clears snapshot if stored URI is unreadable`() = runTest(testDispatcher) {
        every { sessionRepository.load() } returns SessionSnapshot(
            sourceUriString = "content://revoked/1",
            durationUs = 5_000_000L,
            cuts = emptyList(),
            playheadUs = 0L,
            exportModeName = ExportMode.FAST_STREAM_COPY.name
        )
        coEvery { metadataReader.read(any()) } returns Result.failure(SecurityException("Revoked"))

        viewModel.restoreLastSessionIfAvailable()
        advanceUntilIdle()

        verify { sessionRepository.clear() }
        assertNull(viewModel.uiState.value.video)
    }

    @Test
    fun `session restore runs once per ViewModel so recreation keeps current edits`() = runTest(testDispatcher) {
        every { sessionRepository.load() } returns SessionSnapshot(
            sourceUriString = "content://test/1",
            durationUs = 10_000_000L,
            cuts = listOf(TimeRangeUs(1_000_000L, 2_000_000L)),
            playheadUs = 500_000L,
            exportModeName = ExportMode.FAST_STREAM_COPY.name
        )
        coEvery { metadataReader.read(any()) } returns Result.success(video1)
        coEvery { directoryScanner.scanSiblings(any(), any()) } returns playlist

        viewModel.restoreLastSessionIfAvailable()
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.edl.normalizedCuts.size)

        // A new edit, then the Activity is recreated and asks again: nothing is reloaded.
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(5_000_000L, 6_000_000L)))
        viewModel.restoreLastSessionIfAvailable()
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.edl.normalizedCuts.size)
        verify(exactly = 1) { sessionRepository.load() }
    }

    @Test
    fun `session restore is skipped when a video is already open`() = runTest(testDispatcher) {
        openClip1()
        advanceUntilIdle()

        viewModel.restoreLastSessionIfAvailable()
        advanceUntilIdle()

        verify(exactly = 0) { sessionRepository.load() }
        assertEquals("clip1.mp4", viewModel.uiState.value.video?.displayName)
    }

    @Test
    fun `cancel is ignored once the export is being written out`() = runTest(testDispatcher) {
        coEvery {
            exportCoordinator.export(any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            val onProgress = arg<(ExportProgress) -> Unit>(7)
            onProgress(ExportProgress(0.95f, ExportPhase.WRITING))
            assertTrue(viewModel.uiState.value.isFinalizingExport)
            viewModel.onEvent(EditorEvent.CancelExport)
            ExportOutcome.Saved("content://test/1_edited", replacedSource = false)
        }
        openClip1()
        advanceUntilIdle()
        viewModel.onEvent(EditorEvent.AddCut(TimeRangeUs(1_000_000L, 3_000_000L)))

        viewModel.onEvent(EditorEvent.ExportSaveAsNew)
        advanceUntilIdle()

        assertEquals("Saved as clip1_edited.mp4. You can keep cutting.", viewModel.uiState.value.statusMessage)
    }

    @Test
    fun `playback tick follows the player only while it plays`() = runTest(testDispatcher) {
        openClip1()
        advanceUntilIdle()

        every { playerBridge.isPlaying() } returns false
        every { playerBridge.currentPositionUs() } returns 4_000_000L
        viewModel.onPlaybackTick()
        assertEquals(0L, viewModel.uiState.value.playheadUs)

        every { playerBridge.isPlaying() } returns true
        viewModel.onPlaybackTick()
        assertEquals(4_000_000L, viewModel.uiState.value.playheadUs)
        assertTrue(viewModel.uiState.value.isPlaying)
    }
}
