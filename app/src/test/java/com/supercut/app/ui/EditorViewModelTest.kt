package com.supercut.app.ui

import android.net.Uri
import app.cash.turbine.test
import com.supercut.app.edl.TimeRangeUs
import com.supercut.app.export.ExportMode
import com.supercut.app.export.ExportOutcome
import com.supercut.app.export.ExportTarget
import com.supercut.app.media.DirectoryPlaylist
import com.supercut.app.media.DirectoryScanner
import com.supercut.app.media.DirectoryVideoEntry
import com.supercut.app.media.MetadataReader
import com.supercut.app.media.VideoMetadata
import com.supercut.app.session.SessionRepository
import com.supercut.app.session.SessionSnapshot
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
        isHdr = false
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
        durationUs = 8_000_000L
    )

    private fun stubExport(answer: (ExportTarget) -> ExportOutcome) {
        coEvery {
            exportCoordinator.export(any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            val onProgress = arg<(Float) -> Unit>(7)
            onProgress(0.5f)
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
}
