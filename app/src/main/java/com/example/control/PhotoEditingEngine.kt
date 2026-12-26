package com.example.control

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

enum class PhotoFilter {
    NONE,
    GRAYSCALE,
    SEPIA,
    WARM,
    COOL,
    VIVID,
}

data class PhotoEditOptions(
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val exposure: Float = 0f,
    val rotateDegrees: Float = 0f,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val cropSquare: Boolean = false,
    val aspectRatio: String? = null, // "1:1", "16:9", "9:16", "4:3"
    val maxDimension: Int? = null,
    val filter: PhotoFilter = PhotoFilter.NONE,
    val overlayText: String? = null,
)

/**
 * Real native Android Bitmap photo editing engine.
 * Preserves the original source image, exports verified JPEGs to both app workspace
 * and MediaStore Pictures/NexPilot (zero broad storage permissions required).
 */
object PhotoEditingEngine {

    private const val EDITS_DIR = "Edits"
    private const val WORKSPACE_DIR = "NexPilot"

    fun parseFilter(raw: String?): PhotoFilter = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "grayscale", "greyscale", "bw", "black_and_white", "black and white" -> PhotoFilter.GRAYSCALE
        "sepia", "vintage" -> PhotoFilter.SEPIA
        "warm" -> PhotoFilter.WARM
        "cool" -> PhotoFilter.COOL
        "vivid", "vibrant" -> PhotoFilter.VIVID
        else -> PhotoFilter.NONE
    }

    internal fun buildColorMatrix(options: PhotoEditOptions): ColorMatrix {
        val satValue = when (options.filter) {
            PhotoFilter.GRAYSCALE -> 0f
            PhotoFilter.VIVID -> (options.saturation * 1.35f).coerceIn(0f, 2.5f)
            else -> options.saturation.coerceIn(0f, 2.5f)
        }
        val combined = ColorMatrix().apply { setSaturation(satValue) }

        val c = options.contrast.coerceIn(0.3f, 2.5f)
        val expOffset = options.exposure.coerceIn(-2f, 2f) * 32f
        val b = (options.brightness.coerceIn(-100f, 100f) + expOffset).coerceIn(-140f, 140f)
        val t = (1f - c) * 128f + b
        combined.postConcat(
            ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        )

        when (options.filter) {
            PhotoFilter.SEPIA -> combined.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        0.393f, 0.769f, 0.189f, 0f, 0f,
                        0.349f, 0.686f, 0.168f, 0f, 0f,
                        0.272f, 0.534f, 0.131f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
            )

            PhotoFilter.WARM -> combined.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.08f, 0f, 0f, 0f, 12f,
                        0f, 1.02f, 0f, 0f, 4f,
                        0f, 0f, 0.90f, 0f, -8f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
            )

            PhotoFilter.COOL -> combined.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        0.92f, 0f, 0f, 0f, -8f,
                        0f, 1.01f, 0f, 0f, 2f,
                        0f, 0f, 1.12f, 0f, 14f,
                        0f, 0f, 0f, 1f, 0f,
                    )
                )
            )

            else -> Unit
        }
        return combined
    }

    internal fun computeCropBounds(
        width: Int,
        height: Int,
        cropSquare: Boolean,
        aspectRatio: String?,
    ): RectF {
        val ratio = when {
            cropSquare -> 1f
            aspectRatio == "1:1" -> 1f
            aspectRatio == "16:9" -> 16f / 9f
            aspectRatio == "9:16" -> 9f / 16f
            aspectRatio == "4:3" -> 4f / 3f
            aspectRatio == "3:4" -> 3f / 4f
            else -> return RectF(0f, 0f, width.toFloat(), height.toFloat())
        }
        val currentRatio = width.toFloat() / height.toFloat().coerceAtLeast(1f)
        return if (currentRatio > ratio) {
            val newW = height * ratio
            val left = (width - newW) / 2f
            RectF(left, 0f, left + newW, height.toFloat())
        } else {
            val newH = width / ratio
            val top = (height - newH) / 2f
            RectF(0f, top, width.toFloat(), top + newH)
        }
    }

    suspend fun editAndSave(
        context: Context,
        sourceUri: Uri,
        options: PhotoEditOptions,
    ): Result<WorkspaceFileEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val original = context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            } ?: throw IllegalStateException("Could not decode the selected image.")

            // 1. Crop
            val cropRect = computeCropBounds(
                width = original.width,
                height = original.height,
                cropSquare = options.cropSquare,
                aspectRatio = options.aspectRatio,
            )
            val cropX = cropRect.left.toInt().coerceIn(0, (original.width - 1).coerceAtLeast(0))
            val cropY = cropRect.top.toInt().coerceIn(0, (original.height - 1).coerceAtLeast(0))
            val cropW = cropRect.width().toInt().coerceIn(1, original.width - cropX)
            val cropH = cropRect.height().toInt().coerceIn(1, original.height - cropY)
            val cropped = Bitmap.createBitmap(original, cropX, cropY, cropW, cropH)

            // 2. Rotate, Flip & Resize
            val transform = Matrix()
            if (options.flipHorizontal || options.flipVertical) {
                transform.postScale(
                    if (options.flipHorizontal) -1f else 1f,
                    if (options.flipVertical) -1f else 1f,
                    cropped.width / 2f,
                    cropped.height / 2f,
                )
            }
            if (options.rotateDegrees % 360f != 0f) {
                transform.postRotate(options.rotateDegrees)
            }
            val maxDim = options.maxDimension?.coerceIn(128, 4096)
            if (maxDim != null) {
                val longest = maxOf(cropped.width, cropped.height).toFloat()
                if (longest > maxDim) {
                    val scale = maxDim / longest
                    transform.postScale(scale, scale)
                }
            }
            val transformed = Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, transform, true)

            // 3. Apply ColorMatrix adjustments & filters + optional text overlay
            val edited = Bitmap.createBitmap(transformed.width, transformed.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(edited)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(buildColorMatrix(options))
            }
            canvas.drawBitmap(transformed, 0f, 0f, paint)

            val overlay = options.overlayText?.trim().orEmpty()
            if (overlay.isNotEmpty()) {
                val textSize = (minOf(edited.width, edited.height) * 0.065f).coerceIn(24f, 120f)
                val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(190, 0, 0, 0)
                    this.textSize = textSize
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    this.textSize = textSize
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                val tx = edited.width / 2f
                val ty = edited.height - textSize * 1.15f
                canvas.drawText(overlay.take(80), tx + 2f, ty + 2f, shadowPaint)
                canvas.drawText(overlay.take(80), tx, ty, textPaint)
            }

            // 4. Encode JPEG & verify non-empty bytes
            val outStream = ByteArrayOutputStream()
            if (!edited.compress(Bitmap.CompressFormat.JPEG, 92, outStream)) {
                throw IllegalStateException("JPEG encoding failed.")
            }
            val jpegBytes = outStream.toByteArray()
            if (jpegBytes.isEmpty()) {
                throw IllegalStateException("Edited image output is empty.")
            }

            if (transformed !== cropped && transformed !== original) transformed.recycle()
            if (cropped !== original) cropped.recycle()
            edited.recycle()
            original.recycle()

            val fileName = "nexpilot_edit_${System.currentTimeMillis()}.jpg"
            val root = context.getExternalFilesDir(WORKSPACE_DIR) ?: File(context.filesDir, "nexpilot")
            val dir = File(root, EDITS_DIR).apply { if (!exists()) mkdirs() }
            val outFile = File(dir, fileName)
            outFile.writeBytes(jpegBytes)
            if (!outFile.exists() || outFile.length() <= 0L) {
                throw IllegalStateException("Saved photo verification failed.")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStorePictures(context, fileName, jpegBytes)
            }

            val shareUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile,
            )
            WorkspaceFileEntry(
                name = fileName,
                uri = shareUri,
                mimeType = "image/jpeg",
                sizeBytes = outFile.length(),
                lastModifiedMs = outFile.lastModified(),
            )
        }
    }

    private fun saveToMediaStorePictures(context: Context, fileName: String, bytes: ByteArray) {
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$WORKSPACE_DIR")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
    }
}
