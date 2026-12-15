package com.mesamanager.native_app.ai

import android.util.Log

private const val TAG = "LlamaJni"

/**
 * JNI bindings for the llama.cpp native library.
 *
 * HOW TO ENABLE:
 * 1. Install Android NDK in Android Studio (SDK Manager → SDK Tools → NDK and CMake)
 * 2. Add to android-native/app/build.gradle.kts:
 *      externalNativeBuild {
 *          cmake {
 *              path = "src/main/cpp/CMakeLists.txt"
 *              version = "3.22.1"
 *          }
 *      }
 *      defaultConfig {
 *          ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
 *          externalNativeBuild {
 *              cmake { arguments += listOf("-DANDROID_STL=c++_shared") }
 *          }
 *      }
 * 3. See src/main/cpp/CMakeLists.txt for llama.cpp integration instructions.
 * 4. Run: ./gradlew :app:assembleDebug
 *
 * Until the native library is compiled, tryLoad() returns false and the app
 * uses OllamaProvider or regex NLP as fallback — no crash.
 */
object LlamaJni {

    private var nativeLoaded = false

    fun tryLoad(): Boolean {
        if (nativeLoaded) return true
        return try {
            System.loadLibrary("llama_jni")
            nativeLoaded = true
            Log.i(TAG, "llama_jni native library loaded successfully")
            true
        } catch (e: UnsatisfiedLinkError) {
            Log.i(TAG, "llama_jni not available (native library not compiled): ${e.message}")
            false
        }
    }

    fun isLoaded() = nativeLoaded

    // ── JNI declarations (implemented in src/main/cpp/llama_jni.cpp) ──────────

    /**
     * Initialises a llama.cpp context from a GGUF model file.
     * @param modelPath absolute path to the .gguf file
     * @param contextSize token context window (2048 or 4096 recommended)
     * @param threads number of CPU threads (0 = auto)
     * @return opaque handle (> 0 on success, 0 on failure)
     */
    external fun init(modelPath: String, contextSize: Int, threads: Int): Long

    /**
     * Runs a single chat completion.
     * @param handle from [init]
     * @param promptJson JSON-encoded list of messages [{role,content},...]
     * @param maxNewTokens maximum tokens to generate
     * @return JSON response: {"content": "...", "tool_call": null} or {"error": "..."}
     */
    external fun chat(handle: Long, promptJson: String, maxNewTokens: Int): String

    /**
     * Cancels an in-progress generation.
     */
    external fun cancel(handle: Long)

    /**
     * Frees the model and context from memory.
     */
    external fun free(handle: Long)

    /**
     * Returns approximate RAM usage of the loaded model in MB.
     */
    external fun getMemoryUsageMb(handle: Long): Int
}
