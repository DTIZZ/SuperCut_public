package com.supercut.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.supercut.app.edl.TimeRangeUs
import com.supercut.app.export.ExportForegroundService
import com.supercut.app.export.ExportDestinationResolver
import com.supercut.app.export.ExportMode
import com.supercut.app.export.ExportNaming
import com.supercut.app.export.ExportOutcome
import com.supercut.app.export.ExportResult
import com.supercut.app.export.ExportTarget
import com.supercut.app.export.FastCutEngine
import com.supercut.app.export.PreciseCutEngine
import com.supercut.app.export.VideoExportManager
import com.supercut.app.export.WriteAccess
import com.supercut.app.media.PlayerController
import com.supercut.app.media.VideoDirectoryScanner
import com.supercut.app.media.VideoMetadataReader
import com.supercut.app.session.SessionStore
import com.supercut.app.ui.EditorEvent
import com.supercut.app.ui.EditorScreen
import com.supercut.app.ui.EditorViewModel
import com.supercut.app.ui.ExportCoordinator
import com.supercut.app.ui.PlayerBridge
import com.supercut.app.ui.theme.SuperCutTheme
import android.content.IntentSender
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var playerController: PlayerController
    private lateinit var viewModel: EditorViewModel

    private val openVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            tryPersistGrant(uri)
            viewModel.onEvent(EditorEvent.OpenVideo(uri.toString()))
        }
    }

    private val openFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            tryPersistGrant(treeUri)
            viewModel.onEvent(EditorEvent.OpenDirectoryTree(treeUri.toString()))
        }
    }

    private val createExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("video/mp4")
    ) { destUri: Uri? ->
        if (destUri != null) {
            viewModel.onEvent(EditorEvent.StartExport(destUri.toString()))
        }
    }

    /** System "allow SuperCut to modify this video?" prompt used when replacing a gallery file. */
    private var pendingWriteConsent: CompletableDeferred<Boolean>? = null

    private val writeConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        pendingWriteConsent?.complete(result.resultCode == RESULT_OK)
        pendingWriteConsent = null
    }

    private suspend fun requestWriteConsent(intentSender: IntentSender): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingWriteConsent?.complete(false)
        pendingWriteConsent = deferred
        return try {
            writeConsentLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
            deferred.await()
        } catch (_: IllegalStateException) {
            false
        } catch (_: IntentSender.SendIntentException) {
            false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        playerController = PlayerController(applicationContext)
        viewModel = createViewModel()

        // Poll ExoPlayer position at ~20Hz while playing without allocating per frame
        lifecycleScope.launch {
            while (isActive) {
                if (playerController.player.isPlaying) {
                    viewModel.onPlayerPositionTick(
                        positionUs = playerController.currentPositionUs(),
                        isPlaying = true
                    )
                }
                delay(50L)
            }
        }

        // Observe foreground service notification Cancel action
        lifecycleScope.launch {
            ExportForegroundService.cancelRequested.collect { cancelled ->
                if (cancelled) {
                    viewModel.onEvent(EditorEvent.CancelExport)
                }
            }
        }

        val incomingUri = extractIncomingVideoUri(intent)
        if (incomingUri != null) {
            tryPersistGrant(incomingUri)
            viewModel.onEvent(EditorEvent.OpenVideo(incomingUri.toString()))
        } else if (savedInstanceState == null) {
            viewModel.restoreLastSessionIfAvailable()
        }

        setContent {
            SuperCutTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                EditorScreen(
                    uiState = uiState,
                    player = playerController.player,
                    onEvent = viewModel::onEvent,
                    onPickVideo = { openVideoLauncher.launch(arrayOf("video/*")) },
                    onPickFolder = { openFolderLauncher.launch(null) },
                    onPickExportDestination = { suggested ->
                        createExportLauncher.launch(suggested)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val uri = extractIncomingVideoUri(intent) ?: return
        tryPersistGrant(uri)
        viewModel.onEvent(EditorEvent.OpenVideo(uri.toString()))
    }

    override fun onDestroy() {
        playerController.release()
        super.onDestroy()
    }

    private fun extractIncomingVideoUri(intent: Intent?): Uri? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data
            else -> null
        }
    }

    /** Keeps read+write access across restarts where offered, falling back to read-only. */
    private fun tryPersistGrant(uri: Uri) {
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        for (flags in intArrayOf(read or write, read)) {
            try {
                contentResolver.takePersistableUriPermission(uri, flags)
                return
            } catch (_: SecurityException) {
                // Normal on Knox / Secure Folder / transient providers, or write not offered
            } catch (_: IllegalArgumentException) {
                // Transient URI without persistable flag
            }
        }
    }

    private fun createViewModel(): EditorViewModel {
        val appContext = applicationContext
        val metadataReader = VideoMetadataReader(appContext, Dispatchers.IO)
        val directoryScanner = VideoDirectoryScanner(appContext, Dispatchers.IO)
        val sessionStore = SessionStore(appContext)
        val exportManager = VideoExportManager(
            context = appContext,
            fastCutEngine = FastCutEngine(appContext, Dispatchers.IO),
            preciseCutEngine = PreciseCutEngine(appContext, Dispatchers.Main),
            ioDispatcher = Dispatchers.IO
        )

        val playerBridge = object : PlayerBridge {
            override fun load(uriString: String) = playerController.load(Uri.parse(uriString))
            override fun unload() = playerController.unload()
            override fun play() = playerController.play()
            override fun pause() = playerController.pause()
            override fun togglePlayPause() = playerController.togglePlayPause()
            override fun seekScrubbing(positionUs: Long) = playerController.seekScrubbing(positionUs)
            override fun seekExact(positionUs: Long) = playerController.seekExact(positionUs)
            override fun isPlaying(): Boolean = playerController.player.isPlaying
            override fun currentPositionUs(): Long = playerController.currentPositionUs()
        }

        val destinations = ExportDestinationResolver(appContext, Dispatchers.IO)

        val exportCoordinator = object : ExportCoordinator {
            override suspend fun export(
                sourceUriString: String,
                treeUriString: String?,
                sourceDisplayName: String,
                target: ExportTarget,
                keptSegments: List<TimeRangeUs>,
                rotationDegrees: Int,
                mode: ExportMode,
                onProgress: (Float) -> Unit
            ): ExportOutcome {
                val sourceUri = Uri.parse(sourceUriString)
                val replacing = target is ExportTarget.ReplaceSource

                // Settle where the result goes (and any permission prompt) before doing the work.
                val destinationUri: Uri = when (target) {
                    ExportTarget.ReplaceSource -> when (val access = destinations.resolveWritable(sourceUri)) {
                        is WriteAccess.Writable -> access.uri
                        is WriteAccess.NeedsConsent ->
                            if (requestWriteConsent(access.intentSender)) {
                                access.uri
                            } else {
                                return ExportOutcome.Failed(
                                    "Permission to replace the original was not given. Nothing was changed."
                                )
                            }
                        WriteAccess.Denied -> return ExportOutcome.Failed(
                            "This file can't be overwritten from here. Save as a new file instead."
                        )
                    }
                    is ExportTarget.NewSibling ->
                        destinations.createSibling(
                            source = sourceUri,
                            treeUri = treeUriString?.let { Uri.parse(it) },
                            displayName = target.displayName
                        ) ?: return ExportOutcome.NeedsPicker(target.displayName)
                    is ExportTarget.Picked -> Uri.parse(target.uriString)
                }

                ExportForegroundService.start(appContext)
                val result = try {
                    exportManager.exportToSaf(
                        sourceUri = sourceUri,
                        destinationUri = destinationUri,
                        keptSegments = keptSegments,
                        rotationDegrees = rotationDegrees,
                        mode = mode,
                        replacingSource = replacing,
                        recoveryName = ExportNaming.editedName(sourceDisplayName),
                        onProgress = { progress ->
                            ExportForegroundService.updateProgress(appContext, progress)
                            onProgress(progress)
                        }
                    )
                } finally {
                    ExportForegroundService.stop(appContext)
                }

                return when (result) {
                    is ExportResult.Success -> {
                        destinations.publish(destinationUri)
                        ExportOutcome.Saved(
                            uriString = if (replacing) sourceUriString else destinationUri.toString(),
                            replacedSource = replacing
                        )
                    }
                    ExportResult.Cancelled -> {
                        // Don't leave an empty file behind; the original is never deleted.
                        if (!replacing) withContext(NonCancellable) { destinations.deleteQuietly(destinationUri) }
                        ExportOutcome.Cancelled
                    }
                    is ExportResult.Error -> {
                        if (!replacing) withContext(NonCancellable) { destinations.deleteQuietly(destinationUri) }
                        ExportOutcome.Failed(result.message)
                    }
                }
            }
        }

        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return EditorViewModel(
                    metadataReader = metadataReader,
                    directoryScanner = directoryScanner,
                    sessionRepository = sessionStore,
                    exportCoordinator = exportCoordinator,
                    playerBridge = playerBridge,
                    mainDispatcher = Dispatchers.Main.immediate,
                    ioDispatcher = Dispatchers.IO
                ) as T
            }
        }
        return ViewModelProvider(this, factory)[EditorViewModel::class.java]
    }
}
