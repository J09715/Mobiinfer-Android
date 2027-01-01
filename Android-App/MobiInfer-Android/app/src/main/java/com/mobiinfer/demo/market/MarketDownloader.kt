package com.mobiinfer.demo.market

import android.content.Context
import android.util.Log
import com.mobiinfer.demo.ModelDownloadMirrors
import com.mobiinfer.demo.ModelStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.TimeZone

/**
 * Downloads market GGUF entries straight into the app-owned import root so the
 * existing [com.mobiinfer.demo.ScannedModelRegistry] picks them up with no
 * extra loading path. Built-in entries keep using ModelDownloadService.
 */
object MarketDownloader {
    private const val TAG = "MarketDownloader"

    data class Progress(
        val modelId: String,
        val fileIndex: Int,
        val fileCount: Int,
        val fraction: Float,
        val message: String,
    )

    class DownloadFailed(message: String, cause: Throwable? = null) : IOException(message, cause)

    fun canDownload(entry: MarketEntry): Boolean {
        if (entry.isBuiltin) return true
        if (entry.format != MarketFormat.GGUF && entry.format != MarketFormat.TTS) return false
        if (entry.source.hfRepo.isNullOrBlank() && entry.source.msRepo.isNullOrBlank()) return false
        return entry.files.any { it.role == MarketFileRole.MAIN }
    }

    fun targetDir(context: Context, entry: MarketEntry): File =
        File(ModelStorage.importRoot(context.applicationContext), "market-${entry.id}")

    fun isInstalled(context: Context, entry: MarketEntry): Boolean {
        val dir = targetDir(context, entry)
        val mainFiles = entry.files.filter { it.role == MarketFileRole.MAIN }
        if (mainFiles.isEmpty()) return false
        return mainFiles.all { file ->
            val dest = File(dir, file.path)
            dest.isFile && (file.bytes <= 0L || dest.length() == file.bytes)
        }
    }

    fun delete(context: Context, entry: MarketEntry): Boolean {
        val dir = targetDir(context, entry)
        return !dir.exists() || dir.deleteRecursively()
    }

    suspend fun download(
        context: Context,
        entry: MarketEntry,
        onProgress: (Progress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        if (!canDownload(entry)) throw DownloadFailed("Entry ${entry.id} is not downloadable")
        val dir = targetDir(context, entry)
        if (!dir.isDirectory && !dir.mkdirs()) throw DownloadFailed("Cannot create ${dir.name}")
        val files = entry.files.filter {
            it.role == MarketFileRole.MAIN || it.role == MarketFileRole.PROJECTOR || it.role == MarketFileRole.DRAFT
        }
        if (files.none { it.role == MarketFileRole.MAIN }) throw DownloadFailed("No main file")
        val totalBytes = files.filter { !it.optional }.sumOf { it.bytes }.coerceAtLeast(1L)
        var finishedBytes = 0L
        for ((index, file) in files.withIndex()) {
            currentCoroutineContext().ensureActive()
            val dest = File(dir, file.path)
            try {
                downloadOne(entry, file, dest) { writtenInFile ->
                    val done = finishedBytes + writtenInFile
                    val fraction = (done.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                    onProgress(Progress(entry.id, index, files.size, fraction, file.path))
                }
                finishedBytes += if (file.bytes > 0L) file.bytes else dest.length()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (file.optional) {
                    Log.w(TAG, "Skipping optional file ${file.path}", e)
                    dest.delete()
                    continue
                }
                throw DownloadFailed("Download failed: ${file.path}", e)
            }
        }
        dir
    }

    private suspend fun downloadOne(
        entry: MarketEntry,
        file: MarketFile,
        dest: File,
        onWritten: (Long) -> Unit,
    ) {
        val sources = ModelDownloadMirrors.buildFileSources(
            msRepo = entry.source.msRepo,
            msBranch = "master",
            hfRepo = entry.source.hfRepo,
            hfBranch = entry.source.branch,
            relativePath = file.remotePath,
            preferGlobal = ModelDownloadMirrors.shouldPreferGlobal(
                Locale.getDefault().toLanguageTag(),
                TimeZone.getDefault().id,
            ),
        )
        if (sources.isEmpty()) throw DownloadFailed("No mirror source for ${file.path}")
        var lastError: Exception? = null
        for (source in sources) {
            currentCoroutineContext().ensureActive()
            try {
                fetchResumable(source.url, file, dest, onWritten)
                verify(file, dest)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Mirror ${source.label} failed for ${file.path}", e)
                lastError = e
            }
        }
        throw lastError ?: DownloadFailed("All mirrors failed for ${file.path}")
    }

    private suspend fun fetchResumable(
        url: String,
        file: MarketFile,
        dest: File,
        onWritten: (Long) -> Unit,
    ) {
        var existing = if (dest.isFile) dest.length() else 0L
        if (file.bytes > 0L && existing > file.bytes) {
            dest.delete()
            existing = 0L
        }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MobiInfer-Market/1.0")
            if (existing > 0L) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            val code = connection.responseCode
            val append = when (code) {
                HttpURLConnection.HTTP_PARTIAL -> existing > 0L
                HttpURLConnection.HTTP_OK -> false
                416 -> {
                    // Already have every byte the server has; verify() decides.
                    onWritten(existing)
                    return
                }
                else -> throw IOException("HTTP $code")
            }
            if (!append && dest.isFile) dest.delete()
            val startOffset = if (append) existing else 0L
            connection.inputStream.use { input ->
                FileOutputStream(dest, append).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var written = startOffset
                    var lastReport = -1L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        // Report at most every 256 KB to keep UI updates cheap.
                        if (written - lastReport >= 256 * 1024) {
                            lastReport = written
                            onWritten(written)
                        }
                    }
                    onWritten(written)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun verify(file: MarketFile, dest: File) {
        if (!dest.isFile) throw IOException("Missing ${file.path}")
        if (file.bytes > 0L && dest.length() != file.bytes) {
            throw IOException("Size mismatch for ${file.path}: ${dest.length()} != ${file.bytes}")
        }
        val expected = file.sha256?.lowercase(Locale.ROOT)?.takeIf { it.length == 64 } ?: return
        val actual = sha256(dest)
        if (actual != expected) {
            dest.delete()
            throw IOException("Checksum mismatch for ${file.path}")
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
