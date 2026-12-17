package com.mesamanager.native_app.ai

import android.util.Log

private const val TAG = "LlamaJni"

/**
 * JNI bindings for libllama_jni.so (llama.cpp compiled with the Android NDK).
 *
 * Native source: app/src/main/cpp/llama_jni.cpp — llama.cpp is a git submodule at
 * app/src/main/cpp/llama.cpp and is built by Gradle (externalNativeBuild / CMake)
 * for arm64-v8a and armeabi-v7a (add x86_64 with -Pllama.abis=... for emulators).
 *
 * If the .so is missing for the device ABI, [tryLoad] returns false and the app
 * keeps using OllamaProvider / regex NLP — no crash.
 *
 * Threading: a handle must not be used by two [generate] calls at the same time.
 * [LocalLlamaProvider] serialises access with a Mutex. [cancel] is thread-safe.
 */
object LlamaJni {

    @Volatile private var nativeLoaded = false

    @Synchronized
    fun tryLoad(): Boolean {
        if (nativeLoaded) return true
        return try {
            System.loadLibrary("llama_jni")
            if (!cpuSupported()) {
                // arm64 build needs ARMv8.2 dotprod+fp16; older cores would crash (SIGILL).
                Log.w(TAG, "llama_jni loaded but CPU unsupported — local AI disabled")
                return false
            }
            nativeLoaded = true
            Log.i(TAG, "llama_jni native library loaded")
            true
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "llama_jni not available for this ABI: ${e.message}")
            false
        }
    }

    fun isLoaded() = nativeLoaded

    // ── JNI declarations (implemented in src/main/cpp/llama_jni.cpp) ──────────

    external fun allocate(): Long

    /**
     * Loads a GGUF model and creates an inference context.
     * @param threads CPU threads (0 = auto: cores-2, clamped to 2..4)
     * @return opaque handle (!= 0 on success, 0 on failure)
     */
    external fun init(handle: Long, modelPath: String, contextSize: Int, threads: Int): Long

    /**
     * Formats the conversation with the model's built-in chat template and
     * generates the assistant reply. Stateless: the KV cache is cleared per call.
     * If the prompt does not fit in the context the oldest non-system messages
     * are dropped natively.
     *
     * @param roles    "system" | "user" | "assistant" per message
     * @param contents UTF-8 bytes of each message
     * @param temperature <= 0 → greedy decoding
     * @param seed     sampler seed (-1 = random)
     * @return generated text as UTF-8 bytes
     * @throws IllegalStateException on failure or cancellation ("Cancelled")
     */
    external fun generate(
        handle: Long,
        roles: Array<String>,
        contents: Array<ByteArray>,
        maxNewTokens: Int,
        temperature: Float,
        seed: Int,
    ): ByteArray

    /** Requests cancellation of the in-progress [generate] on this handle. */
    external fun cancel(handle: Long)

    /** Frees the model and context. The handle is invalid afterwards. */
    external fun free(handle: Long)

    /** Size of the loaded model weights in MB. */
    external fun getMemoryUsageMb(handle: Long): Int

    /** False on ARMv8.0 arm64 cores lacking dotprod/fp16 (the arm64 build requires them). */
    external fun cpuSupported(): Boolean

    /** llama.cpp/ggml CPU feature string (NEON, DOTPROD, ...), for diagnostics. */
    external fun systemInfo(): String
}
