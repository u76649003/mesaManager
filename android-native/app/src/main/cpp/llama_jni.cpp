/**
 * MesaManager — llama.cpp JNI bridge
 *
 * This file implements the native side of LlamaJni.kt.
 *
 * COMPILE REQUIREMENT: llama.cpp must be present at:
 *   app/src/main/cpp/llama.cpp/
 *
 * See CMakeLists.txt for build instructions.
 *
 * Until llama.cpp source is present, this file is SCAFFOLDING ONLY.
 * The Kotlin side (LlamaJni.kt) catches UnsatisfiedLinkError gracefully.
 */

#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <cstring>

#define LOG_TAG "LlamaJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// ── Uncomment when llama.cpp is present ───────────────────────────────────────
// #include "llama.cpp/include/llama.h"
// #include "llama.cpp/ggml/include/ggml.h"

// ── Handle registry ───────────────────────────────────────────────────────────
// In production, store llama_context* keyed by handle (int64).
// For now: stubs only.

struct LlamaHandle {
    // llama_model*   model   = nullptr;
    // llama_context* context = nullptr;
    bool           cancel  = false;
    int            ctxSize = 2048;
    std::string    modelPath;
};

// Simple handle pool (non-production — replace with proper map for multi-model support)
static LlamaHandle* gHandle = nullptr;

extern "C" {

/**
 * com.mesamanager.native_app.ai.LlamaJni.init
 * Returns opaque handle > 0 on success, 0 on failure.
 */
JNIEXPORT jlong JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_init(
    JNIEnv* env,
    jobject /* this */,
    jstring modelPath,
    jint contextSize,
    jint threads
) {
    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    LOGI("init: model=%s ctx=%d threads=%d", path, (int)contextSize, (int)threads);

    // ── TODO: Uncomment when llama.cpp is linked ──────────────────────────────
    // llama_backend_init();
    // llama_model_params mparams = llama_model_default_params();
    // llama_model* model = llama_load_model_from_file(path, mparams);
    // if (!model) { LOGE("Failed to load model"); env->ReleaseStringUTFChars(modelPath, path); return 0; }
    // llama_context_params cparams = llama_context_default_params();
    // cparams.n_ctx = contextSize;
    // cparams.n_threads = threads > 0 ? threads : std::thread::hardware_concurrency();
    // llama_context* ctx = llama_new_context_with_model(model, cparams);
    // LlamaHandle* h = new LlamaHandle{ model, ctx, false, (int)contextSize, path };
    // env->ReleaseStringUTFChars(modelPath, path);
    // return reinterpret_cast<jlong>(h);
    // ─────────────────────────────────────────────────────────────────────────

    env->ReleaseStringUTFChars(modelPath, path);
    // Stub: return 0 (failure) until llama.cpp is linked
    LOGE("llama.cpp not linked — stub returning 0");
    return 0L;
}

/**
 * com.mesamanager.native_app.ai.LlamaJni.chat
 */
JNIEXPORT jstring JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_chat(
    JNIEnv* env,
    jobject /* this */,
    jlong handle,
    jstring promptJson,
    jint maxNewTokens
) {
    const char* prompt = env->GetStringUTFChars(promptJson, nullptr);
    LOGI("chat: handle=%lld maxTokens=%d", (long long)handle, (int)maxNewTokens);
    env->ReleaseStringUTFChars(promptJson, prompt);

    // ── TODO: Implement with llama_decode / llama_sampling etc. ──────────────
    // LlamaHandle* h = reinterpret_cast<LlamaHandle*>(handle);
    // ... tokenise, decode, sample, return JSON response

    std::string errorJson = R"({"error":"llama.cpp not compiled"})";
    return env->NewStringUTF(errorJson.c_str());
}

/**
 * com.mesamanager.native_app.ai.LlamaJni.cancel
 */
JNIEXPORT void JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_cancel(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong handle
) {
    if (handle == 0) return;
    // LlamaHandle* h = reinterpret_cast<LlamaHandle*>(handle);
    // h->cancel = true;
    LOGI("cancel: handle=%lld", (long long)handle);
}

/**
 * com.mesamanager.native_app.ai.LlamaJni.free
 */
JNIEXPORT void JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_free(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong handle
) {
    if (handle == 0) return;
    // LlamaHandle* h = reinterpret_cast<LlamaHandle*>(handle);
    // llama_free(h->context);
    // llama_free_model(h->model);
    // delete h;
    LOGI("free: handle=%lld", (long long)handle);
}

/**
 * com.mesamanager.native_app.ai.LlamaJni.getMemoryUsageMb
 */
JNIEXPORT jint JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_getMemoryUsageMb(
    JNIEnv* /* env */,
    jobject /* this */,
    jlong handle
) {
    if (handle == 0) return 0;
    // LlamaHandle* h = reinterpret_cast<LlamaHandle*>(handle);
    // return (int)(llama_get_state_size(h->context) / (1024 * 1024));
    return 0;
}

} // extern "C"
