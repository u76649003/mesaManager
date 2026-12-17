package com.mesamanager.native_app.ai

import java.io.File
import java.io.RandomAccessFile

/**
 * The single on-device assistant model (AND-006). There is no model picker and no
 * download from the app: it ships with the install (Play Asset Delivery fast-follow
 * pack "ai_model", or inside the APK assets for the direct-distribution build).
 *
 * Keep [FILE_NAME], [SIZE_BYTES] and [SHA256] in sync with ai_model/build.gradle.kts.
 */
object AssistantModel {
    const val DISPLAY_NAME = "TinyLlama 1.1B Chat v1.0"
    const val QUANTIZATION = "Q4_K_M"
    const val FILE_NAME = "tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf"
    const val SIZE_BYTES = 668_788_096L
    const val SHA256 = "9fecc3b3cd76bba89d504f29b616eedf7da85b96540e490ca5824d3f7d2776a0"
    const val CONTEXT_SIZE = 2048

    /** Asset pack name (ai_model/build.gradle.kts) and path of the GGUF inside its assets. */
    const val PACK_NAME = "ai_model"
    const val ASSET_PATH = "models/$FILE_NAME"

    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian

    /**
     * Reads the GGUF container version from the header (bytes 4..7, little-endian),
     * or null if the file is missing or is not a GGUF file.
     */
    fun readGgufVersion(file: File): Int? = try {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 8) return null
            val header = ByteArray(8)
            raf.readFully(header)
            if (header.leInt(0) != GGUF_MAGIC) null else header.leInt(4)
        }
    } catch (_: Exception) {
        null
    }

    /** Cheap integrity check used before handing the file to llama.cpp. */
    fun isValidModelFile(file: File): Boolean =
        file.isFile && file.length() == SIZE_BYTES && readGgufVersion(file) != null

    fun formatSize(bytes: Long = SIZE_BYTES): String =
        String.format(java.util.Locale("es", "ES"), "%.0f MB", bytes / (1024.0 * 1024.0))

    private fun ByteArray.leInt(off: Int): Int =
        (this[off].toInt() and 0xFF) or
            ((this[off + 1].toInt() and 0xFF) shl 8) or
            ((this[off + 2].toInt() and 0xFF) shl 16) or
            ((this[off + 3].toInt() and 0xFF) shl 24)
}
