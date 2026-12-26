package com.example.control

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class WorkspaceFileEntry(
    val name: String,
    val uri: Uri,
    val mimeType: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

/**
 * Play-Policy-compliant scoped-storage workspace for NexPilot Mobile.
 *
 * - Creates scripts, notes, and `.srt` subtitle files safely (strict path confinement).
 * - Checks Downloads via `MediaStore.Downloads` + app workspace with ZERO broad storage permissions.
 * - Downloads royalty-free SFX / music safely (`https://` only, private/loopback IPs blocked, size cap).
 * - Performs real on-device Bitmap photo adjustments (crop, brightness, contrast, saturation) and saves to MediaStore Pictures.
 * - Imports/shares audio or subtitle files directly into VN, CapCut, InShot, Snapseed, or any installed editor.
 */
object NexPilotFileWorkspace {

    private const val WORKSPACE_DIR = "NexPilot"
    private const val SFX_DIR = "SFX"
    private const val PROJECTS_DIR = "Projects"
    private const val EDITS_DIR = "Edits"
    private const val MAX_DOWNLOAD_BYTES = 25L * 1024L * 1024L // 25 MB safety cap
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    private val SAFE_NAME_REGEX = Regex("[^a-zA-Z0-9._\\- ]")

    @Volatile
    var lastPickedMediaUris: List<Uri> = emptyList()

    internal fun sanitizeFileName(rawName: String, defaultName: String = "nexpilot_file.txt"): String {
        val stripped = rawName
            .replace("..", "")
            .replace('/', '_')
            .replace('\\', '_')
            .replace('\u0000', '_')
            .trim()
        val cleaned = SAFE_NAME_REGEX.replace(stripped, "_")
            .replace(Regex("\\s+"), "_")
            .trim('.', '_', ' ')
            .take(80)
        return cleaned.ifEmpty { defaultName }
    }

    internal fun isSafePublicHttpsUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "https" || host.isBlank()) return false
        if (host == "localhost" || host.endsWith(".local")) return false

        val ipv4Match = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(host)
        if (ipv4Match != null) {
            val octets = ipv4Match.groupValues.drop(1).mapNotNull { it.toIntOrNull() }
            if (octets.size != 4 || octets.any { it !in 0..255 }) return false
            val (a, b) = octets[0] to octets[1]
            if (a == 0 || a == 10 || a == 127) return false
            if (a == 169 && b == 254) return false
            if (a == 172 && b in 16..31) return false
            if (a == 192 && b == 168) return false
        }
        return true
    }

    internal fun buildSrtContent(lines: List<String>, secondsPerCue: Int = 3): String {
        val safeLines = lines.map { it.trim() }.filter { it.isNotEmpty() }
        if (safeLines.isEmpty()) return ""
        val sb = StringBuilder()
        safeLines.forEachIndexed { index, text ->
            val startSec = index * secondsPerCue
            val endSec = startSec + secondsPerCue
            sb.append(index + 1).append('\n')
            sb.append(formatSrtTime(startSec)).append(" --> ").append(formatSrtTime(endSec)).append('\n')
            sb.append(text).append("\n\n")
        }
        return sb.toString()
    }

    private fun formatSrtTime(totalSeconds: Int): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return String.format(Locale.ROOT, "%02d:%02d:%02d,000", h, m, s)
    }

    private fun workspaceDir(context: Context, subFolder: String): File {
        val root = context.getExternalFilesDir(WORKSPACE_DIR)
            ?: File(context.filesDir, "nexpilot")
        val target = File(root, sanitizeFileName(subFolder, PROJECTS_DIR))
        val rootCanonical = root.canonicalPath
        val targetCanonical = target.canonicalPath
        require(targetCanonical == rootCanonical || targetCanonical.startsWith(rootCanonical + File.separator)) {
            "Invalid workspace folder path."
        }
        if (!target.exists()) target.mkdirs()
        return target
    }

    suspend fun createTextFile(
        context: Context,
        rawFileName: String,
        content: String,
        subFolder: String = PROJECTS_DIR,
    ): Result<WorkspaceFileEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = sanitizeFileName(rawFileName, "note.txt").let {
                if (it.contains('.')) it else "$it.txt"
            }
            val dir = workspaceDir(context, subFolder)
            val file = File(dir, safeName)
            val dirCanonical = dir.canonicalPath
            val fileCanonical = file.canonicalPath
            require(fileCanonical.startsWith(dirCanonical + File.separator)) {
                "Invalid file path."
            }
            file.writeText(content, Charsets.UTF_8)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveBytesToDownloads(
                    context = context,
                    fileName = safeName,
                    mimeType = guessMimeType(safeName),
                    bytes = content.toByteArray(Charsets.UTF_8),
                    relativeSubDir = "Download/$WORKSPACE_DIR/$subFolder",
                )
            }

            val shareUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            WorkspaceFileEntry(
                name = safeName,
                uri = shareUri,
                mimeType = guessMimeType(safeName),
                sizeBytes = file.length(),
                lastModifiedMs = file.lastModified(),
            )
        }
    }

    suspend fun createSrtSubtitleFile(
        context: Context,
        title: String,
        captionLines: List<String>,
    ): Result<WorkspaceFileEntry> {
        val safeBase = sanitizeFileName(title, "nexpilot_captions").substringBeforeLast('.')
        val srtBody = buildSrtContent(captionLines)
        return createTextFile(context, "$safeBase.srt", srtBody, PROJECTS_DIR)
    }

    /**
     * Real on-device Photo adjustment (crop + brightness + contrast + saturation) saved to JPEG
     * in workspace & public MediaStore Pictures (API 29+) with zero storage permission.
     */
    suspend fun adjustAndSavePhoto(
        context: Context,
        sourceUri: Uri,
        brightness: Float = 0f,
        contrast: Float = 1f,
        saturation: Float = 1f,
        cropSquare: Boolean = false,
    ): Result<WorkspaceFileEntry> = PhotoEditingEngine.editAndSave(
        context = context,
        sourceUri = sourceUri,
        options = PhotoEditOptions(
            brightness = brightness,
            contrast = contrast,
            saturation = saturation,
            cropSquare = cropSquare,
        ),
    )

    suspend fun listRecentFiles(context: Context, limit: Int = 15): List<WorkspaceFileEntry> =
        withContext(Dispatchers.IO) {
            val entries = mutableListOf<WorkspaceFileEntry>()

            listOf(SFX_DIR, PROJECTS_DIR, EDITS_DIR).forEach { folder ->
                val dir = runCatching { workspaceDir(context, folder) }.getOrNull() ?: return@forEach
                dir.listFiles()?.filter { it.isFile }?.forEach { file ->
                    val uri = runCatching {
                        FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file,
                        )
                    }.getOrNull() ?: return@forEach
                    entries.add(
                        WorkspaceFileEntry(
                            name = file.name,
                            uri = uri,
                            mimeType = guessMimeType(file.name),
                            sizeBytes = file.length(),
                            lastModifiedMs = file.lastModified(),
                        )
                    )
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    val projection = arrayOf(
                        MediaStore.Downloads._ID,
                        MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.MIME_TYPE,
                        MediaStore.Downloads.SIZE,
                        MediaStore.Downloads.DATE_MODIFIED,
                    )
                    context.contentResolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        projection,
                        null,
                        null,
                        "${MediaStore.Downloads.DATE_MODIFIED} DESC",
                    )?.use { cursor ->
                        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                        val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
                        val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                        val modCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
                        var added = 0
                        while (cursor.moveToNext() && added < limit) {
                            val name = cursor.getString(nameCol) ?: continue
                            if (entries.any { it.name == name }) continue
                            val id = cursor.getLong(idCol)
                            val contentUri = Uri.withAppendedPath(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                id.toString(),
                            )
                            entries.add(
                                WorkspaceFileEntry(
                                    name = name,
                                    uri = contentUri,
                                    mimeType = cursor.getString(mimeCol) ?: guessMimeType(name),
                                    sizeBytes = cursor.getLong(sizeCol),
                                    lastModifiedMs = cursor.getLong(modCol) * 1000L,
                                )
                            )
                            added += 1
                        }
                    }
                }
            }

            entries.sortedByDescending { it.lastModifiedMs }.take(limit)
        }

    suspend fun downloadAudioResource(
        context: Context,
        rawUrl: String,
        rawFileName: String,
    ): Result<WorkspaceFileEntry> = withContext(Dispatchers.IO) {
        if (!isSafePublicHttpsUrl(rawUrl)) {
            return@withContext Result.failure(IllegalArgumentException("Only public HTTPS audio links are allowed."))
        }

        val host = runCatching { URI(rawUrl.trim()).host }.getOrNull()
        val isSafeAddress = host != null && runCatching {
            val addrs = InetAddress.getAllByName(host)
            addrs.isNotEmpty() && addrs.none {
                it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress
            }
        }.getOrDefault(false)
        if (!isSafeAddress) {
            return@withContext Result.failure(IllegalArgumentException("Download host is not reachable or allowed."))
        }

        runCatching {
            val safeName = sanitizeFileName(rawFileName, "sound_effect.mp3").let { name ->
                val lower = name.lowercase(Locale.ROOT)
                if (lower.endsWith(".mp3") || lower.endsWith(".wav") || lower.endsWith(".m4a") || lower.endsWith(".ogg")) {
                    name
                } else {
                    "$name.mp3"
                }
            }

            val conn = (URL(rawUrl.trim()).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
            }
            val bytes = try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("Download returned HTTP $code")
                }
                val contentLength = conn.contentLengthLong
                if (contentLength > MAX_DOWNLOAD_BYTES) {
                    throw IllegalStateException("Audio file exceeds 25 MB limit.")
                }
                conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        total += r
                        if (total > MAX_DOWNLOAD_BYTES) {
                            throw IllegalStateException("Audio file exceeds 25 MB limit.")
                        }
                        out.write(buf, 0, r)
                    }
                    out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }

            val dir = workspaceDir(context, SFX_DIR)
            val file = File(dir, safeName)
            file.writeBytes(bytes)

            val mime = guessMimeType(safeName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveBytesToDownloads(
                    context = context,
                    fileName = safeName,
                    mimeType = mime,
                    bytes = bytes,
                    relativeSubDir = "Download/$WORKSPACE_DIR/$SFX_DIR",
                )
            }

            val shareUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            WorkspaceFileEntry(
                name = safeName,
                uri = shareUri,
                mimeType = mime,
                sizeBytes = file.length(),
                lastModifiedMs = file.lastModified(),
            )
        }
    }

    private fun saveBytesToDownloads(
        context: Context,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        relativeSubDir: String,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, relativeSubDir)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
    }

    fun openDownloadsViewer(context: Context): Boolean {
        val intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun openGoogleSfxSearch(context: Context, query: String): Boolean {
        val safeQuery = query.trim().ifEmpty { "whoosh transition" }
        val encoded = URLEncoder.encode("$safeQuery royalty free sound effect mp3 download", "UTF-8")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun importFileIntoEditor(
        context: Context,
        entry: WorkspaceFileEntry,
        targetEditorPackage: String? = null,
    ): Boolean {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = entry.mimeType
            putExtra(Intent.EXTRA_STREAM, entry.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val canTargetDirectly = !targetEditorPackage.isNullOrBlank() &&
            context.packageManager.getLaunchIntentForPackage(targetEditorPackage) != null

        return runCatching {
            if (canTargetDirectly) {
                sendIntent.setPackage(targetEditorPackage)
                context.startActivity(sendIntent)
            } else {
                val chooser = Intent.createChooser(sendIntent, "Import into editor").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(chooser)
            }
            true
        }.getOrDefault(false)
    }

    fun openPlayStoreForPackage(context: Context, packageName: String): Boolean {
        val marketIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://details?id=${Uri.encode(packageName)}"),
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=${Uri.encode(packageName)}"),
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

        return runCatching {
            context.startActivity(marketIntent)
            true
        }.getOrElse {
            runCatching {
                context.startActivity(webIntent)
                true
            }.getOrDefault(false)
        }
    }

    fun guessMimeType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "m4a" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "srt" -> "application/x-subrip"
        "json" -> "application/json"
        "txt", "md" -> "text/plain"
        "mp4" -> "video/mp4"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        else -> "*/*"
    }
}
