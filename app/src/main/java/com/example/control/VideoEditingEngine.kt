package com.example.control

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

data class VideoEditPlan(
    val sourceUri: Uri,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long? = null,
    val removeAudio: Boolean = false,
    val backgroundAudioUri: Uri? = null,
    val rotationDegrees: Float = 0f,
    val targetHeightPx: Int? = null, // e.g., 1080 for Full HD, 720 for HD
)

data class VideoEditOutput(
    val fileEntry: WorkspaceFileEntry,
    val durationMs: Long,
    val width: Int,
    val height: Int,
)

/**
 * Real native Android video editing pipeline powered by Jetpack Media3 Transformer.
 * Supports real trimming, mute original audio, background music track replacement/composition,
 * rotation, Full HD resizing, cancellation, progress callbacks, Movies/NexPilot export,
 * and MediaMetadataRetriever output verification.
 */
object VideoEditingEngine {

    private const val WORKSPACE_DIR = "NexPilot"
    private const val EXPORTS_DIR = "VideoExports"

    @Volatile
    private var activeTransformer: Transformer? = null

    fun cancelActiveExport() {
        val t = activeTransformer ?: return
        Handler(Looper.getMainLooper()).post {
            runCatching { t.cancel() }
        }
    }

    internal fun computeTrimBounds(
        sourceDurationMs: Long,
        trimStartMs: Long,
        trimEndMs: Long?,
    ): Pair<Long, Long> {
        val safeStart = trimStartMs.coerceAtLeast(0L).coerceAtMost((sourceDurationMs - 200L).coerceAtLeast(0L))
        val safeEnd = (trimEndMs ?: sourceDurationMs)
            .coerceAtMost(sourceDurationMs.coerceAtLeast(safeStart + 200L))
            .coerceAtLeast(safeStart + 200L)
        return safeStart to safeEnd
    }

    fun inspectVideoDurationMs(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun exportVideo(
        context: Context,
        plan: VideoEditPlan,
        onProgress: ((percent: Int) -> Unit)? = null,
    ): Result<VideoEditOutput> {
        val sourceDuration = withContext(Dispatchers.IO) { inspectVideoDurationMs(context, plan.sourceUri) }
        val (startMs, endMs) = if (sourceDuration > 0L) {
            computeTrimBounds(sourceDuration, plan.trimStartMs, plan.trimEndMs)
        } else {
            plan.trimStartMs.coerceAtLeast(0L) to (plan.trimEndMs ?: Long.MAX_VALUE)
        }

        val root = context.getExternalFilesDir(WORKSPACE_DIR) ?: File(context.filesDir, "nexpilot")
        val exportDir = File(root, EXPORTS_DIR).apply { if (!exists()) mkdirs() }
        val fileName = "nexpilot_video_${System.currentTimeMillis()}.mp4"
        val outFile = File(exportDir, fileName)

        val clipBuilder = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
        if (sourceDuration > 0L || (plan.trimEndMs != null && plan.trimEndMs > startMs)) {
            clipBuilder.setEndPositionMs(endMs)
        }

        val videoItem = MediaItem.Builder()
            .setUri(plan.sourceUri)
            .setClippingConfiguration(clipBuilder.build())
            .build()

        val videoEffects = buildList<Effect> {
            if (plan.rotationDegrees % 360f != 0f) {
                add(ScaleAndRotateTransformation.Builder().setRotationDegrees(plan.rotationDegrees).build())
            }
            val h = plan.targetHeightPx?.coerceIn(360, 2160)
            if (h != null) {
                add(Presentation.createForHeight(h))
            }
        }

        val editedVideo = EditedMediaItem.Builder(videoItem)
            .setRemoveAudio(plan.removeAudio || plan.backgroundAudioUri != null)
            .apply {
                if (videoEffects.isNotEmpty()) {
                    setEffects(Effects(emptyList(), videoEffects))
                }
            }
            .build()

        val mainHandler = Handler(Looper.getMainLooper())

        val exportResult = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Result<Unit>> { cont ->
                var progressRunnable: Runnable? = null
                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) {
                        progressRunnable?.let { mainHandler.removeCallbacks(it) }
                        activeTransformer = null
                        if (cont.isActive) cont.resume(Result.success(Unit))
                    }

                    override fun onError(
                        composition: Composition,
                        result: ExportResult,
                        exception: ExportException,
                    ) {
                        progressRunnable?.let { mainHandler.removeCallbacks(it) }
                        activeTransformer = null
                        if (cont.isActive) cont.resume(Result.failure(exception))
                    }
                }

                val transformer = Transformer.Builder(context)
                    .addListener(listener)
                    .build()
                activeTransformer = transformer

                cont.invokeOnCancellation {
                    progressRunnable?.let { mainHandler.removeCallbacks(it) }
                    runCatching { transformer.cancel() }
                    activeTransformer = null
                }

                try {
                    val audioUri = plan.backgroundAudioUri
                    if (audioUri != null) {
                        val audioItem = MediaItem.Builder()
                            .setUri(audioUri)
                            .setClippingConfiguration(clipBuilder.build())
                            .build()
                        val editedAudio = EditedMediaItem.Builder(audioItem)
                            .setRemoveVideo(true)
                            .build()
                        val videoSeq = EditedMediaItemSequence.Builder(editedVideo).build()
                        val audioSeq = EditedMediaItemSequence.Builder(editedAudio).build()
                        val composition = Composition.Builder(listOf(videoSeq, audioSeq)).build()
                        transformer.start(composition, outFile.absolutePath)
                    } else {
                        transformer.start(editedVideo, outFile.absolutePath)
                    }

                    if (onProgress != null) {
                        val holder = ProgressHolder()
                        val poll = object : Runnable {
                            override fun run() {
                                val state = runCatching { transformer.getProgress(holder) }.getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
                                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                                    onProgress(holder.progress.coerceIn(0, 100))
                                }
                                if (state != Transformer.PROGRESS_STATE_NOT_STARTED && cont.isActive) {
                                    mainHandler.postDelayed(this, 350L)
                                }
                            }
                        }
                        progressRunnable = poll
                        mainHandler.postDelayed(poll, 350L)
                    }
                } catch (e: Exception) {
                    activeTransformer = null
                    if (cont.isActive) cont.resume(Result.failure(e))
                }
            }
        }

        if (exportResult.isFailure) {
            runCatching { outFile.delete() }
            return Result.failure(exportResult.exceptionOrNull() ?: IllegalStateException("Video export failed."))
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                if (!outFile.exists() || outFile.length() <= 0L) {
                    throw IllegalStateException("Exported video file is missing or empty.")
                }

                val retriever = MediaMetadataRetriever()
                val durationMs: Long
                val width: Int
                val height: Int
                try {
                    retriever.setDataSource(outFile.absolutePath)
                    durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                } finally {
                    runCatching { retriever.release() }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    saveToMediaStoreMovies(context, fileName, outFile)
                }

                val shareUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    outFile,
                )
                VideoEditOutput(
                    fileEntry = WorkspaceFileEntry(
                        name = fileName,
                        uri = shareUri,
                        mimeType = "video/mp4",
                        sizeBytes = outFile.length(),
                        lastModifiedMs = outFile.lastModified(),
                    ),
                    durationMs = durationMs,
                    width = width,
                    height = height,
                )
            }
        }
    }

    private fun saveToMediaStoreMovies(context: Context, fileName: String, sourceFile: File) {
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/$WORKSPACE_DIR")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
    }
}
