package com.supercut.app.export

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Frame-accurate re-encode cut engine backed by Media3 [Transformer].
 */
@OptIn(UnstableApi::class)
class PreciseCutEngine(
    private val context: Context,
    private val mainDispatcher: CoroutineDispatcher
) : CutEngine {

    override suspend fun export(
        request: ExportRequest,
        onProgress: (Float) -> Unit
    ): ExportResult = withContext(mainDispatcher) {
        if (request.keptSegments.isEmpty()) {
            return@withContext ExportResult.Error("No kept segments to export")
        }

        val editedItems = request.keptSegments.map { segment ->
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(segment.startUs / 1_000L)
                .setEndPositionMs(segment.endUs / 1_000L)
                .build()
            val mediaItem = MediaItem.Builder()
                .setUri(request.sourceUri)
                .setClippingConfiguration(clipping)
                .build()
            EditedMediaItem.Builder(mediaItem).build()
        }

        val sequence = EditedMediaItemSequence.Builder(editedItems).build()
        val composition = Composition.Builder(listOf(sequence)).build()

        suspendCancellableCoroutine<ExportResult> { continuation ->
            val transformer = Transformer.Builder(context.applicationContext)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(
                        composition: Composition,
                        exportResult: androidx.media3.transformer.ExportResult
                    ) {
                        if (continuation.isActive) {
                            onProgress(1f)
                            continuation.resume(ExportResult.Success(request.outputFile))
                        }
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: androidx.media3.transformer.ExportResult,
                        exportException: ExportException
                    ) {
                        if (continuation.isActive) {
                            continuation.resume(
                                ExportResult.Error(
                                    exportException.message ?: "Transformer export failed",
                                    exportException
                                )
                            )
                        }
                    }
                })
                .build()

            continuation.invokeOnCancellation {
                transformer.cancel()
            }

            transformer.start(composition, request.outputFile.absolutePath)

            // Poll Transformer progress cleanly on mainDispatcher while active
            val progressHolder = ProgressHolder()
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val pollRunnable = object : Runnable {
                override fun run() {
                    if (!continuation.isActive) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((progressHolder.progress / 100f).coerceIn(0f, 1f))
                    }
                    handler.postDelayed(this, 100L)
                }
            }
            handler.post(pollRunnable)
            continuation.invokeOnCancellation {
                handler.removeCallbacks(pollRunnable)
            }
        }
    }
}
