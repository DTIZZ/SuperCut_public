package com.supercut.app

import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.supercut.app.export.DefaultExportCoordinator
import com.supercut.app.export.ExportDestinationResolver
import com.supercut.app.export.ExportForegroundService
import com.supercut.app.export.FastCutEngine
import com.supercut.app.export.PreciseCutEngine
import com.supercut.app.export.VideoExportManager
import com.supercut.app.media.PlayerController
import com.supercut.app.media.VideoDirectoryScanner
import com.supercut.app.media.VideoMetadataReader
import com.supercut.app.media.VideoUris
import com.supercut.app.session.SessionStore
import com.supercut.app.ui.EditorEvent
import com.supercut.app.ui.EditorScreen
import com.supercut.app.ui.EditorViewModel
import com.supercut.app.ui.theme.SuperCutTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Thin host for the editor: wires system pickers and prompts to the [EditorViewModel].
 *
 * Everything long-lived (player, export pipeline) is created inside the ViewModel factory,
 * so it belongs to the ViewModel and never holds on to this Activity.
 */
class MainActivity : ComponentActivity() {

    private val app get() = application as SuperCutApplication

    private val viewModel: EditorViewModel by viewModels {
        viewModelFactory { initializer { createEditorViewModel(app) } }
    }

    private val openVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) openVideo(uri)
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
        if (destUri != null) viewModel.onEvent(EditorEvent.StartExport(destUri.toString()))
    }

    /** Result of the system "allow SuperCut to modify this video?" prompt. */
    private val writeConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        app.writeConsent.onResult(result.resultCode == RESULT_OK)
    }

    private val launchWriteConsent: (IntentSender) -> Unit = { sender ->
        writeConsentLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app.writeConsent.attach(launchWriteConsent)

        // Follow playback at ~20Hz while the editor is visible.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    viewModel.onPlaybackTick()
                    delay(PLAYBACK_TICK_MS)
                }
            }
        }

        // Cancel action on the export notification.
        lifecycleScope.launch {
            ExportForegroundService.cancelRequests.collect {
                viewModel.onEvent(EditorEvent.CancelExport)
            }
        }

        // A recreated Activity (savedInstanceState != null) must not re-open the launch intent:
        // that would throw away the cuts. Either way the session is restored at most once.
        val incomingUri = if (savedInstanceState == null) extractIncomingVideoUri(intent) else null
        if (incomingUri != null) {
            openVideo(incomingUri)
        } else {
            viewModel.restoreLastSessionIfAvailable()
        }

        setContent {
            SuperCutTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                EditorScreen(
                    uiState = uiState,
                    player = viewModel.player,
                    onEvent = viewModel::onEvent,
                    onPickVideo = { openVideoLauncher.launch(arrayOf("video/*")) },
                    onPickFolder = { openFolderLauncher.launch(null) },
                    onPickExportDestination = { suggested -> createExportLauncher.launch(suggested) }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractIncomingVideoUri(intent)?.let(::openVideo)
    }

    override fun onDestroy() {
        app.writeConsent.detach(launchWriteConsent)
        super.onDestroy()
    }

    private fun openVideo(uri: Uri) {
        tryPersistGrant(uri)
        viewModel.onEvent(EditorEvent.OpenVideo(uri.toString()))
    }

    /** VIEW/EDIT intents from other apps; only `content://` URIs are accepted. */
    private fun extractIncomingVideoUri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_VIEW && intent?.action != Intent.ACTION_EDIT) return null
        return intent.data?.takeIf { VideoUris.isAcceptableIncoming(it) }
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

    private companion object {
        const val PLAYBACK_TICK_MS = 50L

        /** Builds the editor and everything it owns from application-scoped objects only. */
        fun createEditorViewModel(app: SuperCutApplication): EditorViewModel {
            val exportManager = VideoExportManager(
                context = app,
                fastCutEngine = FastCutEngine(app, Dispatchers.IO),
                preciseCutEngine = PreciseCutEngine(app, Dispatchers.Main),
                ioDispatcher = Dispatchers.IO
            )
            return EditorViewModel(
                metadataReader = VideoMetadataReader(app, Dispatchers.IO),
                directoryScanner = VideoDirectoryScanner(app, Dispatchers.IO),
                sessionRepository = SessionStore(app),
                exportCoordinator = DefaultExportCoordinator(
                    context = app,
                    destinations = ExportDestinationResolver(app, Dispatchers.IO),
                    exportManager = exportManager,
                    writeConsent = app.writeConsent
                ),
                playerBridge = PlayerController(app),
                mainDispatcher = Dispatchers.Main.immediate,
                ioDispatcher = Dispatchers.IO
            )
        }
    }
}
