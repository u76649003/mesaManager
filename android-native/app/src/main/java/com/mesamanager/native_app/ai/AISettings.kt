package com.mesamanager.native_app.ai

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistent AI configuration stored in SharedPreferences.
 * Avoids hardcoding Ollama URL or model names.
 *
 * @param userId Optional authenticated user ID (Supabase UUID). When provided, the
 *               assistant name is stored under a per-user key so each account on the
 *               same device can have its own wake-word name. All other settings remain
 *               device-level (shared across users on the same install).
 */
class AISettings(context: Context, private val userId: String? = null) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("ai_settings", Context.MODE_PRIVATE)

    // ── Ollama ────────────────────────────────────────────────────────────────

    /**
     * Base URL for the Ollama server.
     * Default is 10.0.2.2 (Android emulator host) — change to actual PC IP for real devices.
     */
    var ollamaUrl: String
        get() = prefs.getString("ollama_url", DEFAULT_OLLAMA_URL) ?: DEFAULT_OLLAMA_URL
        set(v) = prefs.edit().putString("ollama_url", v.trimEnd('/')).apply()

    var ollamaModel: String
        get() = prefs.getString("ollama_model", DEFAULT_OLLAMA_MODEL) ?: DEFAULT_OLLAMA_MODEL
        set(v) = prefs.edit().putString("ollama_model", v).apply()

    var ollamaEnabled: Boolean
        get() = prefs.getBoolean("ollama_enabled", true)
        set(v) = prefs.edit().putBoolean("ollama_enabled", v).apply()

    // ── Local llama.cpp ───────────────────────────────────────────────────────

    var localModelFileName: String
        get() = prefs.getString("local_model_file", DEFAULT_MODEL_FILENAME) ?: DEFAULT_MODEL_FILENAME
        set(v) = prefs.edit().putString("local_model_file", v).apply()

    var localModelEnabled: Boolean
        get() = prefs.getBoolean("local_model_enabled", false)
        set(v) = prefs.edit().putBoolean("local_model_enabled", v).apply()

    var localContextSize: Int
        get() = prefs.getInt("local_context_size", DEFAULT_CONTEXT_SIZE)
        set(v) = prefs.edit().putInt("local_context_size", v).apply()

    // ── Gemini ────────────────────────────────────────────────────────────────

    /**
     * Gemini API key — read from BuildConfig (local.properties gemini.api_key),
     * or overridden by user at runtime.
     */
    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", com.mesamanager.native_app.BuildConfig.GEMINI_API_KEY)
            ?.takeIf { it.isNotBlank() }
            ?: com.mesamanager.native_app.BuildConfig.GEMINI_API_KEY
        set(v) = prefs.edit().putString("gemini_api_key", v).apply()

    var geminiModel: String
        get() = prefs.getString("gemini_model", DEFAULT_GEMINI_MODEL) ?: DEFAULT_GEMINI_MODEL
        set(v) = prefs.edit().putString("gemini_model", v).apply()

    val geminiEnabled: Boolean
        get() = geminiApiKey.isNotBlank()

    // ── Web app ───────────────────────────────────────────────────────────────

    /** Base URL of the web app — used to build payment links sent to guests. */
    var webBaseUrl: String
        get() = prefs.getString("web_base_url", "") ?: ""
        set(v) = prefs.edit().putString("web_base_url", v.trimEnd('/')).apply()

    // ── Provider preference ───────────────────────────────────────────────────

    /**
     * "local" = prefer llama.cpp on-device (falls back to Ollama)
     * "ollama" = use Ollama only
     * "auto" = try local first, then Ollama
     */
    var preferredProvider: String
        get() = prefs.getString("preferred_provider", "auto") ?: "auto"
        set(v) = prefs.edit().putString("preferred_provider", v).apply()

    // ── Assistant name ────────────────────────────────────────────────────────

    /**
     * Wake-word name: "ey [assistantName]". Default "Mesa".
     * Each user (device install) can change this in app settings.
     */
    var assistantName: String
        get() {
            val key = if (userId != null) "assistant_name_$userId" else "assistant_name"
            return prefs.getString(key, DEFAULT_ASSISTANT_NAME)
                ?.trim()?.ifBlank { DEFAULT_ASSISTANT_NAME } ?: DEFAULT_ASSISTANT_NAME
        }
        set(v) {
            val key = if (userId != null) "assistant_name_$userId" else "assistant_name"
            prefs.edit().putString(key, v.trim().ifBlank { DEFAULT_ASSISTANT_NAME }).apply()
        }

    companion object {
        const val DEFAULT_OLLAMA_URL = "http://10.0.2.2:11434"
        const val DEFAULT_OLLAMA_MODEL = "qwen2.5:1.5b"
        const val DEFAULT_CONTEXT_SIZE = 2048
        const val DEFAULT_MODEL_FILENAME = "qwen2.5-1.5b-instruct-q4_k_m.gguf"

        // Recommended GGUF download URL (Hugging Face)
        const val DEFAULT_GEMINI_MODEL = "gemini-2.0-flash"

        // Recommended GGUF download URL (Hugging Face)
        const val DEFAULT_MODEL_URL =
            "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf"

        // Approximate model size in bytes (~1.1 GB)
        const val DEFAULT_MODEL_SIZE_BYTES: Long = 1_100_000_000L

        const val DEFAULT_ASSISTANT_NAME = "Mesa"
    }
}
