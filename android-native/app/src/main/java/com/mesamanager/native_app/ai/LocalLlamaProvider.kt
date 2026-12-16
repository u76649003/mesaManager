package com.mesamanager.native_app.ai

import com.mesamanager.native_app.util.SafeErrors

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

private const val TAG = "LocalLlamaProvider"
private const val MAX_NEW_TOKENS = 400

/**
 * On-device inference provider using llama.cpp via JNI.
 *
 * Status: Native library NOT yet compiled.
 * isAvailable() returns false until:
 *   1. The JNI library is compiled (see LlamaJni.kt for instructions)
 *   2. A GGUF model file has been downloaded to the app's files directory
 *
 * When unavailable, the pipeline falls back to OllamaProvider or regex NLP.
 * No crashes or exceptions are propagated to the user.
 */
class LocalLlamaProvider(
    private val context: Context,
    private val settings: AISettings,
) : AIProvider {

    override val name = "LocalLlamaProvider"

    private var modelHandle: Long = 0L
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile private var cancelRequested = false

    // ── Availability check ────────────────────────────────────────────────────

    override suspend fun isAvailable(): Boolean {
        if (!settings.localModelEnabled) return false
        if (!LlamaJni.tryLoad()) return false
        return getModelFile()?.exists() == true
    }

    fun getModelFile(): File? {
        val name = settings.localModelFileName
        if (name.isBlank()) return null
        return File(context.filesDir, "models/$name")
    }

    fun isModelDownloaded(): Boolean = getModelFile()?.exists() == true

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    suspend fun loadModel(): Boolean = withContext(Dispatchers.IO) {
        if (modelHandle != 0L) return@withContext true  // already loaded
        val modelFile = getModelFile() ?: return@withContext false
        if (!modelFile.exists()) return@withContext false
        if (!LlamaJni.isLoaded() && !LlamaJni.tryLoad()) return@withContext false

        val handle = LlamaJni.init(
            modelPath = modelFile.absolutePath,
            contextSize = settings.localContextSize,
            threads = 0,
        )
        return@withContext if (handle > 0) {
            modelHandle = handle
            Log.i(TAG, "Model loaded: ${modelFile.name}, handle=$handle")
            true
        } else {
            Log.e(TAG, "LlamaJni.init returned 0 — model load failed")
            false
        }
    }

    fun unloadModel() {
        if (modelHandle != 0L) {
            LlamaJni.free(modelHandle)
            modelHandle = 0L
            Log.i(TAG, "Model unloaded")
        }
    }

    // ── Inference ─────────────────────────────────────────────────────────────

    override fun cancel() { cancelRequested = true; if (modelHandle != 0L) LlamaJni.cancel(modelHandle) }

    override suspend fun chat(request: AIRequest): AIResponse = withContext(Dispatchers.IO) {
        cancelRequested = false

        if (modelHandle == 0L) {
            if (!loadModel()) return@withContext AIResponse.Error("Local model not loaded")
        }

        val promptJson = buildPromptJson(request)
        Log.d(TAG, "→ LocalLlama inference, ${request.messages.size} messages")

        val rawResult = try {
            LlamaJni.chat(modelHandle, promptJson, MAX_NEW_TOKENS)
        } catch (e: Exception) {
            SafeErrors.log(TAG, "JNI chat error", e)
            return@withContext AIResponse.Error("Native inference error: ${SafeErrors.redact(e.message).take(200)}", e)
        }

        if (cancelRequested) return@withContext AIResponse.Error("Cancelled")
        Log.d(TAG, "← LocalLlama: ${rawResult.take(300)}")
        parseJniResponse(rawResult)
    }

    // ── Build prompt JSON for JNI ─────────────────────────────────────────────

    private fun buildPromptJson(request: AIRequest): String {
        val arr = buildJsonArray {
            request.messages.forEach { msg ->
                add(buildJsonObject {
                    put("role", msg.role)
                    put("content", msg.content)
                })
            }
        }
        return arr.toString()
    }

    // ── Parse JNI response ────────────────────────────────────────────────────

    /**
     * JNI is expected to return JSON:
     *   {"content": "text response"} — plain answer
     *   {"tool_call": {"name": "...", "arguments": {...}}} — tool invocation
     *   {"error": "..."} — inference error
     */
    private fun parseJniResponse(raw: String): AIResponse {
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            when {
                obj.containsKey("error") -> {
                    val msg = obj["error"]?.jsonPrimitive?.contentOrNull ?: "Unknown JNI error"
                    AIResponse.Error(msg)
                }
                obj.containsKey("tool_call") -> {
                    val tc = obj["tool_call"]!!.jsonObject
                    val name = tc["name"]?.jsonPrimitive?.contentOrNull
                        ?: return AIResponse.Error("tool_call missing name")
                    if (!ToolRegistry.byName.containsKey(name)) {
                        return AIResponse.Text(obj["content"]?.jsonPrimitive?.contentOrNull ?: "")
                    }
                    val argsElement = tc["arguments"]
                    val args: Map<String, Any?> = if (argsElement is JsonObject) {
                        argsElement.entries.associate { (k, v) -> k to v.jsonPrimitive.contentOrNull }
                    } else emptyMap()
                    AIResponse.ToolCall(AIToolCall(name = name, arguments = args))
                }
                else -> {
                    val content = obj["content"]?.jsonPrimitive?.contentOrNull ?: raw
                    AIResponse.Text(content)
                }
            }
        } catch (_: Exception) {
            // JNI returned plain text, not JSON
            AIResponse.Text(raw.trim())
        }
    }

    // ── Memory info ───────────────────────────────────────────────────────────

    fun getMemoryUsageMb(): Int = if (modelHandle != 0L) LlamaJni.getMemoryUsageMb(modelHandle) else 0
}
