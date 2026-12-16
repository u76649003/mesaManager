package com.mesamanager.native_app.data.repository

import android.content.Context
import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

private const val TAG = "ModelRepository"
private const val BUFFER_SIZE = 8192
private const val MIN_VALID_SIZE_BYTES = 10 * 1024 * 1024L  // 10 MB sanity check

sealed class DownloadProgress {
    data class Downloading(val bytesDownloaded: Long, val totalBytes: Long) : DownloadProgress() {
        val percent: Int get() = if (totalBytes > 0) ((bytesDownloaded * 100) / totalBytes).toInt() else 0
    }
    object Validating : DownloadProgress()
    object Complete : DownloadProgress()
    data class Failed(val reason: String) : DownloadProgress()
}

data class ModelInfo(
    val fileName: String,
    val exists: Boolean,
    val sizeBytes: Long,
    val isValid: Boolean,
)

class ModelRepository(private val context: Context) {

    private val modelsDir = File(context.filesDir, "models").also { it.mkdirs() }

    private val http = HttpClient(Android) {
        engine {
            connectTimeout = 15_000
            socketTimeout  = 60_000
        }
        followRedirects = true
    }

    // ── Model file access ─────────────────────────────────────────────────────

    fun getModelFile(fileName: String): File = File(modelsDir, fileName)

    fun getModelInfo(fileName: String): ModelInfo {
        val file = getModelFile(fileName)
        return ModelInfo(
            fileName = fileName,
            exists = file.exists(),
            sizeBytes = if (file.exists()) file.length() else 0,
            isValid = file.exists() && file.length() >= MIN_VALID_SIZE_BYTES,
        )
    }

    fun listDownloadedModels(): List<ModelInfo> =
        modelsDir.listFiles()?.filter { it.extension == "gguf" }?.map { f ->
            ModelInfo(
                fileName = f.name,
                exists = true,
                sizeBytes = f.length(),
                isValid = f.length() >= MIN_VALID_SIZE_BYTES,
            )
        } ?: emptyList()

    // ── Free space check ──────────────────────────────────────────────────────

    fun getFreeSpaceBytes(): Long = modelsDir.freeSpace

    fun hasEnoughSpace(requiredBytes: Long): Boolean = getFreeSpaceBytes() > requiredBytes + 100 * 1024 * 1024

    // ── Download ──────────────────────────────────────────────────────────────

    /**
     * Downloads a GGUF model from [url] and saves it as [fileName] in the models directory.
     * Emits [DownloadProgress] updates.
     *
     * - Writes to "<fileName>.part" and renames atomically when complete, so an
     *   incomplete file is never treated as a model.
     * - Resumes an interrupted download with an HTTP Range request (the .part
     *   file is kept on network errors); falls back to a full download if the
     *   server ignores the Range header.
     * - Verifies GGUF magic and, when [sha256] is given, the SHA-256 digest.
     *
     * Usage:
     *   modelRepo.download(url, fileName).collect { progress -> ... }
     */
    fun download(
        url: String,
        fileName: String,
        expectedSize: Long = 0,
        sha256: String? = null,
    ): Flow<DownloadProgress> = flow {
        val partFile = File(modelsDir, "$fileName.part")
        val finalFile = getModelFile(fileName)

        try {
            val resumeFrom = if (partFile.exists()) partFile.length() else 0L
            Log.i(TAG, "Starting download: $fileName (resume from $resumeFrom bytes)")

            if (expectedSize > 0 && !hasEnoughSpace(expectedSize - resumeFrom)) {
                emit(DownloadProgress.Failed("Espacio insuficiente para el modelo"))
                return@flow
            }

            http.prepareGet(url) {
                if (resumeFrom > 0) header(HttpHeaders.Range, "bytes=$resumeFrom-")
            }.execute { httpResponse ->
                val status = httpResponse.status
                if (status != HttpStatusCode.OK && status != HttpStatusCode.PartialContent) {
                    throw IllegalStateException("HTTP ${status.value}")
                }
                val append = status == HttpStatusCode.PartialContent && resumeFrom > 0
                val contentLength = httpResponse.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                val totalLength = when {
                    contentLength != null && append -> contentLength + resumeFrom
                    contentLength != null -> contentLength
                    else -> expectedSize
                }
                var totalDownloaded = if (append) resumeFrom else 0L
                val channel = httpResponse.bodyAsChannel()
                val buffer = ByteArray(BUFFER_SIZE)
                var lastEmitted = 0L

                FileOutputStream(partFile, append).use { fos ->
                    while (!channel.isClosedForRead) {
                        val bytesRead = channel.readAvailable(buffer)
                        if (bytesRead <= 0) break
                        fos.write(buffer, 0, bytesRead)
                        totalDownloaded += bytesRead
                        // Throttle UI updates to every ~1 MB
                        if (totalDownloaded - lastEmitted >= 1_048_576L || totalDownloaded == totalLength) {
                            lastEmitted = totalDownloaded
                            emit(DownloadProgress.Downloading(totalDownloaded, totalLength))
                        }
                    }
                }
            }

            emit(DownloadProgress.Validating)
            val problem = withContext(Dispatchers.IO) { validateFile(partFile, expectedSize, sha256) }
            if (problem != null) {
                partFile.delete()   // corrupt: a retry must start from scratch
                emit(DownloadProgress.Failed(problem))
                return@flow
            }

            if (finalFile.exists()) finalFile.delete()
            if (partFile.renameTo(finalFile)) {
                Log.i(TAG, "Download complete: ${finalFile.absolutePath} (${finalFile.length()} bytes)")
                emit(DownloadProgress.Complete)
            } else {
                emit(DownloadProgress.Failed("No se pudo mover el archivo descargado"))
            }
        } catch (e: CancellationException) {
            throw e   // keep .part for resume
        } catch (e: Exception) {
            Log.e(TAG, "Download failed: ${e.message}", e)
            // Keep the .part file so the next attempt resumes with a Range request.
            emit(DownloadProgress.Failed("Error de descarga: ${e.message}. Vuelve a intentarlo para reanudar."))
        }
    }.flowOn(Dispatchers.IO)

    /** Returns null if valid, or a user-facing reason. */
    private fun validateFile(file: File, expectedSize: Long, sha256: String?): String? {
        if (file.length() < MIN_VALID_SIZE_BYTES) return "Archivo descargado demasiado pequeño (${file.length()} bytes)"
        if (expectedSize > 0 && file.length() != expectedSize) {
            return "Tamaño inesperado: ${file.length()} de $expectedSize bytes"
        }
        if (!hasGgufMagic(file)) return "El archivo no es un modelo GGUF válido"
        if (!sha256.isNullOrBlank()) {
            val actual = sha256Of(file)
            if (!actual.equals(sha256, ignoreCase = true)) return "Checksum SHA-256 incorrecto"
        }
        return null
    }

    private fun hasGgufMagic(file: File): Boolean = try {
        val magic = ByteArray(4)
        file.inputStream().use { it.read(magic) } == 4 &&
            magic[0] == 0x47.toByte() && magic[1] == 0x47.toByte() &&
            magic[2] == 0x55.toByte() && magic[3] == 0x46.toByte()
    } catch (_: Exception) { false }

    private fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ── Delete ────────────────────────────────────────────────────────────────

    fun deleteModel(fileName: String): Boolean {
        val file = getModelFile(fileName)
        val partFile = File(modelsDir, "$fileName.part")
        partFile.delete()
        return if (file.exists()) file.delete() else false
    }

    // ── Validation ────────────────────────────────────────────────────────────

    suspend fun validateModel(fileName: String): Boolean = withContext(Dispatchers.IO) {
        val file = getModelFile(fileName)
        file.exists() && file.length() >= MIN_VALID_SIZE_BYTES && hasGgufMagic(file)
    }

    /** Bytes already downloaded for an interrupted download (0 if none). */
    fun partialBytes(fileName: String): Long = File(modelsDir, "$fileName.part").let { if (it.exists()) it.length() else 0L }
}
