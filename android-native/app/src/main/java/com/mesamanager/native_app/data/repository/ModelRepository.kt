package com.mesamanager.native_app.data.repository

import android.content.Context
import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File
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
     * Emits [DownloadProgress] updates. Uses a .part file to prevent incomplete files from
     * being mistaken for valid models.
     *
     * Usage:
     *   modelRepo.download(url, fileName).collect { progress -> ... }
     */
    fun download(url: String, fileName: String, expectedSize: Long = 0): Flow<DownloadProgress> = flow {
        val partFile = File(modelsDir, "$fileName.part")
        val finalFile = getModelFile(fileName)

        // Resume from partial download if exists
        val startByte = if (partFile.exists()) partFile.length() else 0L
        Log.i(TAG, "Starting download: $fileName (resume from $startByte bytes)")

        try {
            var totalDownloaded = startByte
            val outStream = partFile.outputStream().let {
                if (startByte > 0) partFile.appendBytes(byteArrayOf())  // just re-open
                partFile.outputStream().also { os ->
                    if (startByte == 0L) os.channel.truncate(0)
                }
            }

            // Simple download (no range request for simplicity — restartable)
            http.prepareGet(url).execute { httpResponse ->
                val totalLength = httpResponse.headers["Content-Length"]?.toLongOrNull() ?: expectedSize
                val channel = httpResponse.bodyAsChannel()
                val buffer = ByteArray(BUFFER_SIZE)

                partFile.outputStream().use { fos ->
                    while (!channel.isClosedForRead) {
                        val bytesRead = channel.readAvailable(buffer)
                        if (bytesRead <= 0) break
                        fos.write(buffer, 0, bytesRead)
                        totalDownloaded += bytesRead
                        emit(DownloadProgress.Downloading(totalDownloaded, totalLength))
                    }
                }
            }

            // Validate
            emit(DownloadProgress.Validating)
            if (partFile.length() < MIN_VALID_SIZE_BYTES) {
                partFile.delete()
                emit(DownloadProgress.Failed("Archivo descargado demasiado pequeño (${partFile.length()} bytes)"))
                return@flow
            }

            // Atomic rename
            if (finalFile.exists()) finalFile.delete()
            if (partFile.renameTo(finalFile)) {
                Log.i(TAG, "Download complete: ${finalFile.absolutePath} (${finalFile.length()} bytes)")
                emit(DownloadProgress.Complete)
            } else {
                emit(DownloadProgress.Failed("No se pudo mover el archivo descargado"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Download failed: ${e.message}", e)
            emit(DownloadProgress.Failed("Error de descarga: ${e.message}"))
        }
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
        if (!file.exists()) return@withContext false
        if (file.length() < MIN_VALID_SIZE_BYTES) return@withContext false
        // Check GGUF magic bytes: "GGUF" = 0x47 0x47 0x55 0x46
        try {
            val magic = ByteArray(4)
            file.inputStream().use { it.read(magic) }
            magic[0] == 0x47.toByte() && magic[1] == 0x47.toByte() &&
            magic[2] == 0x55.toByte() && magic[3] == 0x46.toByte()
        } catch (_: Exception) { false }
    }
}
