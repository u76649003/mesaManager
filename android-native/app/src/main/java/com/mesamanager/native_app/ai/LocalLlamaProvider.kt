package com.mesamanager.native_app.ai

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "LocalLlamaProvider"
private const val MAX_NEW_TOKENS = 256

/**
 * On-device inference provider: llama.cpp via JNI (libllama_jni.so).
 * Works 100% offline: the GGUF ships with the install (see [ModelProvisioner]).
 *
 * isAvailable() is true when:
 *   - libllama_jni.so exists for this device ABI (and the CPU is supported), and
 *   - [ModelProvisioner] has the model file ready.
 *
 * The model is loaded lazily on first use (or eagerly via [loadModel] /
 * [warmUp]) and kept in memory until [unloadModel].
 */
class LocalLlamaProvider(
    private val modelFileProvider: () -> File? = { ModelProvisioner.currentModelFile() },
    private val contextSize: Int = AssistantModel.CONTEXT_SIZE,
) : AIProvider {

    override val name = "LocalLlamaProvider"

    @Volatile private var modelHandle: Long = 0L
    @Volatile private var loadedFileName: String? = null
    @Volatile private var cancelRequested = false

    // Only pointer publication, detachment and atomic abort use this monitor.
    private val gate = Any()
    private var activeHandle = 0L
    private var released = false

    /** Serialises load / generate / unload: one native call per handle at a time. */
    private val lock = Mutex()

    // ── Availability ──────────────────────────────────────────────────────────

    override suspend fun isAvailable(): Boolean = withContext(Dispatchers.IO) {
        LlamaJni.tryLoad() && isModelPresent()
    }

    fun getModelFile(): File? = modelFileProvider()

    fun isModelPresent(): Boolean = getModelFile()?.let { it.exists() && it.length() > 0 } == true

    fun isModelLoaded(): Boolean = modelHandle != 0L

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    suspend fun loadModel(): Boolean = withContext(Dispatchers.IO) { lock.withLock { loadLocked() } }

    private fun loadLocked(): Boolean {
        val discard = synchronized(gate) {
            if (released) return false
            cancelRequested.also { cancelRequested = false }
        }
        if (discard) freeLocked()
        val modelFile = getModelFile() ?: return false
        if (modelHandle != 0L && loadedFileName == modelFile.name) return true
        if (modelHandle != 0L) freeLocked()  // model file moved (e.g. copy → asset pack)
        if (!modelFile.exists()) return false
        if (!LlamaJni.tryLoad()) return false

        val t0 = System.currentTimeMillis()
        val allocated = LlamaJni.allocate()
        synchronized(gate) {
            activeHandle = allocated
            if (released || cancelRequested) {
                activeHandle = 0L
            }
        }
        if (activeHandle == 0L) {
            LlamaJni.free(allocated)
            return false
        }
        val handle = LlamaJni.init(allocated, modelFile.absolutePath, contextSize, 0)
        return if (handle != 0L && !cancelRequested) {
            modelHandle = handle
            loadedFileName = modelFile.name
            Log.i(TAG, "Model loaded: ${modelFile.name} in ${System.currentTimeMillis() - t0} ms")
            true
        } else {
            freeLocked()
            Log.e(TAG, "LlamaJni.init failed for ${modelFile.name}")
            false
        }
    }

    suspend fun unloadModel() = withContext(Dispatchers.IO) { lock.withLock { freeLocked() } }

    private fun freeLocked() {
        val detached = synchronized(gate) {
            modelHandle = 0L
            activeHandle.also { activeHandle = 0L }
        }
        if (detached != 0L) {
            LlamaJni.free(detached)
            Log.i(TAG, "Model unloaded: $loadedFileName")
        }
        modelHandle = 0L
        loadedFileName = null
    }

    /**
     * Non-suspending release for onCleared(): cancels any generation and frees the
     * model once the in-flight native call returns (never frees under a running call).
     */
    fun release() {
        synchronized(gate) { released = true }
        cancel()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { unloadModel() }
    }

    /** Loads the model in the background so the first voice command is fast. */
    suspend fun warmUp(): Boolean = if (isAvailable()) loadModel() else false

    // ── Inference ─────────────────────────────────────────────────────────────

    override fun cancel() = synchronized(gate) {
        cancelRequested = true
        val h = activeHandle
        if (h != 0L) LlamaJni.cancel(h)
    }

    override suspend fun chat(request: AIRequest): AIResponse = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!loadLocked()) return@withLock AIResponse.Error("Local model not loaded")

            val native = LocalPromptAdapter.toNativeMessages(request)
            val roles = native.map { it.role }.toTypedArray()
            val contents = native.map { it.content.toByteArray(Charsets.UTF_8) }.toTypedArray()
            val maxNew = request.maxTokens.coerceIn(16, MAX_NEW_TOKENS)

            val t0 = System.currentTimeMillis()
            val raw = try {
                String(
                    LlamaJni.generate(modelHandle, roles, contents, maxNew, request.temperature, -1),
                    Charsets.UTF_8,
                )
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Native generate failed: ${e.message}")
                return@withLock AIResponse.Error("Local inference error: ${e.message}", e)
            }
            if (cancelRequested) return@withLock AIResponse.Error("Cancelled")

            Log.d(TAG, "← LocalLlama (${System.currentTimeMillis() - t0} ms), ${raw.length} chars")
            LocalPromptAdapter.parseModelOutput(raw, request.tools)
        }
    }

    // ── Diagnostics ───────────────────────────────────────────────────────────

    fun getMemoryUsageMb(): Int = synchronized(gate) {
        if (modelHandle != 0L) LlamaJni.getMemoryUsageMb(modelHandle) else 0
    }
}
