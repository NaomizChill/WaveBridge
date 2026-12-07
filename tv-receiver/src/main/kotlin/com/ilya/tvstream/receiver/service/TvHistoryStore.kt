package com.ilya.tvstream.receiver.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class TvHistoryStore(
    private val baseDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val historyFile = File(baseDir, HISTORY_FILE_NAME)
    private val historyTmpFile = File(baseDir, "$HISTORY_FILE_NAME.tmp")
    private val thumbsDir = File(baseDir, THUMBS_DIR_NAME)
    private val mutex = Mutex()
    private val historyWriteGen = AtomicLong(0L)
    private val clearEpoch = AtomicLong(0L)
    private val inFlightThumbSaves = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun loadHistory(): List<HistoryEntry> = withContext(ioDispatcher) {
        mutex.withLock {
            if (!historyFile.exists()) return@withLock emptyList()
            runCatching {
                val text = historyFile.readText(Charsets.UTF_8)
                json.decodeFromString<List<HistoryEntry>>(text).take(MAX_HISTORY_ENTRIES)
            }.getOrDefault(emptyList())
        }
    }

    suspend fun persistHistory(entries: List<HistoryEntry>) {
        val myWriteGen = historyWriteGen.incrementAndGet()
        withContext(ioDispatcher + NonCancellable) {
            val bounded = entries.take(MAX_HISTORY_ENTRIES)
            val encoded = json.encodeToString(bounded)
            mutex.withLock {
                if (myWriteGen != historyWriteGen.get()) return@withLock
                baseDir.mkdirs()
                writeAtomicText(historyFile, historyTmpFile, encoded)
                pruneThumbnailsLocked(bounded.mapNotNull { sanitizeKey(it.artworkHash) }.toSet())
            }
        }
    }

    suspend fun saveThumbnail(artworkHash: String, rawArtworkBytes: ByteArray) {
        val key = sanitizeKey(artworkHash) ?: return
        if (rawArtworkBytes.isEmpty()) return
        val expectedClearEpoch = clearEpoch.get()
        val saveDone = CompletableDeferred<Unit>()
        inFlightThumbSaves[key] = saveDone
        try {
            withContext(ioDispatcher) {
                val target = File(thumbsDir, "$key.jpg")
                val shouldSkip = mutex.withLock {
                    if (clearEpoch.get() != expectedClearEpoch) {
                        true
                    } else if (target.isFile && target.length() > 0L) {
                        touchFile(target)
                        true
                    } else {
                        false
                    }
                }
                if (shouldSkip) return@withContext

                val jpegBytes = runCatching { downscaleToThumbnailJpeg(rawArtworkBytes) }.getOrNull()
                    ?: return@withContext
                withContext(NonCancellable) {
                    mutex.withLock {
                        if (clearEpoch.get() != expectedClearEpoch) return@withLock
                        if (target.isFile && target.length() > 0L) {
                            touchFile(target)
                        } else {
                            thumbsDir.mkdirs()
                            val tmp = File(thumbsDir, "$key.jpg.tmp")
                            writeAtomicBytes(target, tmp, jpegBytes)
                            touchFile(target)
                            pruneExcessThumbnailsLocked(MAX_THUMBNAIL_BUFFER_ON_DISK)
                        }
                    }
                }
            }
        } finally {
            saveDone.complete(Unit)
            inFlightThumbSaves.remove(key, saveDone)
        }
    }

    suspend fun loadThumbnailBitmap(artworkHash: String): ImageBitmap? {
        val key = sanitizeKey(artworkHash) ?: return null
        return withContext(ioDispatcher) {
            inFlightThumbSaves[key]?.await()
            val file = File(thumbsDir, "$key.jpg")
            val bytes = runCatching {
                if (!file.exists()) return@withContext null
                touchFile(file)
                file.readBytes()
            }.getOrNull() ?: return@withContext null
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
                ?: return@withContext null
            bmp.asImageBitmap()
        }
    }

    suspend fun clearAll() {
        historyWriteGen.incrementAndGet()
        clearEpoch.incrementAndGet()
        withContext(ioDispatcher + NonCancellable) {
            mutex.withLock {
                runCatching { historyTmpFile.delete() }
                runCatching { historyFile.delete() }
                if (thumbsDir.exists()) {
                    thumbsDir.listFiles()?.forEach { f ->
                        runCatching { f.delete() }
                    }
                }
            }
        }
    }

    internal fun thumbsDirForTest(): File = thumbsDir

    internal fun thumbnailFileForTest(artworkHash: String): File {
        val key = sanitizeKey(artworkHash) ?: "invalid"
        return File(thumbsDir, "$key.jpg")
    }

    private fun pruneThumbnailsLocked(activeKeys: Set<String>) {
        val files = thumbsDir.listFiles()?.toList().orEmpty()
        for (file in files) {
            if (file.name.endsWith(".tmp")) {
                runCatching { file.delete() }
                continue
            }
            val key = file.name.removeSuffix(".jpg")
            if (key !in activeKeys) {
                runCatching { file.delete() }
            }
        }
        pruneExcessThumbnailsLocked(MAX_HISTORY_ENTRIES)
    }

    private fun pruneExcessThumbnailsLocked(maxFiles: Int) {
        val jpgs = thumbsDir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") }
            ?.toList()
            .orEmpty()
        if (jpgs.size <= maxFiles) return
        val toDelete = jpgs.sortedBy { it.lastModified() }.take(jpgs.size - maxFiles)
        toDelete.forEach { old -> runCatching { old.delete() } }
    }

    private fun touchFile(file: File) {
        runCatching { file.setLastModified(System.currentTimeMillis()) }
    }

    private fun writeAtomicText(target: File, tmp: File, content: String) {
        tmp.writeText(content, Charsets.UTF_8)
        replaceFile(tmp, target)
    }

    private fun writeAtomicBytes(target: File, tmp: File, bytes: ByteArray) {
        tmp.writeBytes(bytes)
        replaceFile(tmp, target)
    }

    private fun replaceFile(tmp: File, target: File) {
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            runCatching { tmp.delete() }
        }
    }

    private fun downscaleToThumbnailJpeg(rawBytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var sampleSize = 1
        while ((srcW / (sampleSize * 2)) >= THUMBNAIL_MAX_PX &&
            (srcH / (sampleSize * 2)) >= THUMBNAIL_MAX_PX
        ) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null
        var scaled: Bitmap? = null
        return try {
            val curW = decoded.width
            val curH = decoded.height
            val bitmapToCompress = if (curW <= THUMBNAIL_MAX_PX && curH <= THUMBNAIL_MAX_PX) {
                decoded
            } else {
                val scale = THUMBNAIL_MAX_PX.toFloat() / maxOf(curW, curH).toFloat()
                val dstW = (curW * scale).roundToInt().coerceAtLeast(1)
                val dstH = (curH * scale).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, dstW, dstH, true).also { scaled = it }
            }
            ByteArrayOutputStream().use { out ->
                if (bitmapToCompress.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_JPEG_QUALITY, out)) {
                    out.toByteArray()
                } else {
                    null
                }
            }
        } finally {
            scaled?.takeIf { it !== decoded }?.recycle()
            decoded.recycle()
        }
    }

    companion object {
        const val MAX_HISTORY_ENTRIES = TvReceiverCoordinator.MAX_HISTORY_ENTRIES
        private const val MAX_THUMBNAIL_BUFFER_ON_DISK = MAX_HISTORY_ENTRIES + 16
        private const val THUMBNAIL_MAX_PX = 96
        private const val THUMBNAIL_JPEG_QUALITY = 80
        private const val HISTORY_FILE_NAME = "history.json"
        private const val THUMBS_DIR_NAME = "thumbs"

        internal fun sanitizeKey(rawHash: String?): String? {
            if (rawHash.isNullOrBlank()) return null
            if (rawHash.length <= 64 && rawHash.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }) {
                return rawHash
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(rawHash.toByteArray(Charsets.UTF_8))
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }
    }
}
