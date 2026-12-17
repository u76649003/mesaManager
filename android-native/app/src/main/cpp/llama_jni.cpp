/**
 * MesaManager — llama.cpp JNI bridge (libllama_jni.so)
 *
 * Kotlin side: com.mesamanager.native_app.ai.LlamaJni
 *
 * Design:
 *   - One LlamaSession per loaded model (model + context + sampler), returned to
 *     Kotlin as an opaque jlong handle.
 *   - generate() takes the whole conversation each time (stateless API for the
 *     caller): it formats it with the model's built-in chat template, decodes the
 *     prompt and samples until EOG / maxNewTokens / cancel. Internally the KV
 *     cache is kept and only the part of the prompt after the longest common
 *     token prefix with the previous request is decoded (prefix caching), so the
 *     long system prompt + tool list is processed once per session.
 *   - The Kotlin caller serialises calls per handle (Mutex) — this file does not
 *     support concurrent generate() on the same handle.
 *   - Output is returned as UTF-8 bytes (jbyteArray) to avoid JNI "modified UTF-8"
 *     problems with 4-byte characters (emoji, some accents in partial tokens).
 *   - Errors are reported by throwing java.lang.IllegalStateException.
 *
 * Only the public C API in include/llama.h is used (no llama "common" library),
 * so the .so stays small and has no curl/openssl dependencies.
 */

#include <jni.h>
#include <android/log.h>
#include <unistd.h>
#include <sys/auxv.h>

#include <algorithm>
#include <atomic>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "LlamaJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr int kDefaultBatch = 512;
constexpr int kMinThreads   = 2;
constexpr int kMaxThreads   = 4;

struct LlamaSession {
    llama_model*        model   = nullptr;
    llama_context*      ctx     = nullptr;
    const llama_vocab*  vocab   = nullptr;
    std::string         tmpl;               // chat template (GGUF metadata or "chatml")
    int                 n_ctx   = 0;
    int                 n_batch = kDefaultBatch;
    std::atomic<bool>   cancel{false};
    // Tokens currently in the KV cache (seq 0). Used to reuse the common prompt
    // prefix (system prompt + tool list + earlier turns) between requests.
    std::vector<llama_token> cached;
};

std::once_flag gBackendOnce;

void llamaLogCallback(ggml_log_level level, const char* text, void* /*user*/) {
    int prio = ANDROID_LOG_DEBUG;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case GGML_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
        default: return;  // drop DEBUG / CONT noise
    }
    __android_log_print(prio, "llama.cpp", "%s", text);
}

void ensureBackend() {
    std::call_once(gBackendOnce, [] {
        llama_log_set(llamaLogCallback, nullptr);
        llama_backend_init();
        LOGI("llama backend initialised: %s", llama_print_system_info());
    });
}

void throwIllegalState(JNIEnv* env, const std::string& msg) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, msg.c_str());
}

std::string jstringToStd(JNIEnv* env, jstring s) {
    if (!s) return {};
    // GetStringUTFChars returns modified UTF-8; good enough for paths and the
    // Spanish text we pass (BMP only). Supplementary chars would be mangled.
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

std::string jbytesToStd(JNIEnv* env, jbyteArray arr) {
    if (!arr) return {};
    const jsize len = env->GetArrayLength(arr);
    std::string out(static_cast<size_t>(len), '\0');
    if (len > 0) env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(&out[0]));
    return out;
}

int pickThreads(int requested) {
    if (requested > 0) return requested;
    long cpus = sysconf(_SC_NPROCESSORS_ONLN);
    int n = static_cast<int>(cpus) - 2;  // leave headroom for UI / audio threads
    return std::max(kMinThreads, std::min(kMaxThreads, n));
}

/**
 * ggml-cpu for arm64 is compiled for armv8.2-a+dotprod+fp16 (see CMakeLists.txt).
 * On an ARMv8.0 core (e.g. Cortex-A53) those kernels would die with SIGILL, so we
 * check the kernel HWCAPs *before* touching any ggml code. This file itself is
 * built without those extensions, so the check is safe to run on any CPU.
 */
bool cpuSupported() {
#if defined(__aarch64__) && defined(MM_REQUIRE_DOTPROD_FP16)
    constexpr unsigned long kHwcapFphp    = 1UL << 9;   // HWCAP_FPHP
    constexpr unsigned long kHwcapAsimdhp = 1UL << 10;  // HWCAP_ASIMDHP
    constexpr unsigned long kHwcapAsimddp = 1UL << 20;  // HWCAP_ASIMDDP
    const unsigned long hw = getauxval(AT_HWCAP);
    return (hw & kHwcapFphp) && (hw & kHwcapAsimdhp) && (hw & kHwcapAsimddp);
#else
    return true;
#endif
}

bool abortCallback(void* data) {
    auto* s = static_cast<LlamaSession*>(data);
    return s->cancel.load(std::memory_order_relaxed);
}

/** Applies the chat template; returns empty string on failure. */
std::string applyTemplate(const LlamaSession& s, const std::vector<llama_chat_message>& msgs) {
    size_t total = 0;
    for (const auto& m : msgs) total += std::strlen(m.content) + std::strlen(m.role) + 16;
    std::vector<char> buf(std::max<size_t>(total * 2, 1024));
    int32_t n = llama_chat_apply_template(s.tmpl.c_str(), msgs.data(), msgs.size(), true,
                                          buf.data(), static_cast<int32_t>(buf.size()));
    if (n < 0) return {};
    if (static_cast<size_t>(n) > buf.size()) {
        buf.resize(static_cast<size_t>(n));
        n = llama_chat_apply_template(s.tmpl.c_str(), msgs.data(), msgs.size(), true,
                                      buf.data(), static_cast<int32_t>(buf.size()));
        if (n < 0) return {};
    }
    return std::string(buf.data(), static_cast<size_t>(n));
}

std::vector<llama_token> tokenize(const LlamaSession& s, const std::string& text) {
    int32_t n = -llama_tokenize(s.vocab, text.c_str(), static_cast<int32_t>(text.size()),
                                nullptr, 0, /*add_special*/ true, /*parse_special*/ true);
    if (n <= 0) return {};
    std::vector<llama_token> out(static_cast<size_t>(n));
    int32_t got = llama_tokenize(s.vocab, text.c_str(), static_cast<int32_t>(text.size()),
                                 out.data(), n, true, true);
    if (got < 0) return {};
    out.resize(static_cast<size_t>(got));
    return out;
}

std::string tokenToPiece(const LlamaSession& s, llama_token tok) {
    char buf[256];
    int32_t n = llama_token_to_piece(s.vocab, tok, buf, sizeof(buf), 0, /*special*/ false);
    if (n < 0) {
        std::string big(static_cast<size_t>(-n), '\0');
        n = llama_token_to_piece(s.vocab, tok, &big[0], -n, 0, false);
        return n > 0 ? big.substr(0, static_cast<size_t>(n)) : std::string();
    }
    return std::string(buf, static_cast<size_t>(n));
}

/** Decodes tokens[start..) at positions starting from pos0. Logits only for the last one. */
int decodeTokens(LlamaSession& s, llama_batch_ext* batch, const std::vector<llama_token>& tokens,
                 llama_pos pos0) {
    const int total = static_cast<int>(tokens.size());
    for (int i = 0; i < total; i += s.n_batch) {
        const int chunk = std::min(s.n_batch, total - i);
        llama_batch_ext_clear(batch);
        for (int j = 0; j < chunk; ++j) {
            const int k = i + j;
            const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[static_cast<size_t>(k)]);
            if (idx < 0) return -100 + idx;
            const llama_pos p = pos0 + k;
            llama_batch_ext_set_pos(batch, idx, &p);
            llama_batch_ext_set_output_logits(batch, idx, k == total - 1);
        }
        const int32_t rc = llama_process(s.ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
        if (rc != 0) return rc;
    }
    return 0;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_allocate(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new LlamaSession());
}

JNIEXPORT jlong JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_init(
    JNIEnv* env, jobject /*this*/, jlong handle, jstring jModelPath, jint contextSize, jint threads) {
    if (!cpuSupported()) {
        LOGE("CPU lacks dotprod/fp16 required by this build — refusing to load");
        return 0;
    }
    ensureBackend();
    const std::string path = jstringToStd(env, jModelPath);
    LOGI("init: model=%s ctx=%d threads=%d", path.c_str(), (int) contextSize, (int) threads);

    auto* s = reinterpret_cast<LlamaSession*>(handle);
    llama_model_params mparams = llama_model_default_params();
    mparams.progress_callback = [](float, void* data) { return !abortCallback(data); };
    mparams.progress_callback_user_data = s;
    mparams.n_gpu_layers = 0;  // CPU only on Android
    llama_model* model = llama_model_load_from_file(path.c_str(), mparams);
    if (!model) {
        LOGE("llama_model_load_from_file failed: %s", path.c_str());
        return 0;
    }


    s->model = model;
    s->vocab = llama_model_get_vocab(model);

    const int nThreads = pickThreads(threads);
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx           = contextSize > 0 ? static_cast<uint32_t>(contextSize) : 2048u;
    cparams.n_batch         = kDefaultBatch;
    cparams.n_ubatch        = kDefaultBatch;
    cparams.n_threads       = nThreads;
    cparams.n_threads_batch = nThreads;
    cparams.no_perf         = true;
    cparams.abort_callback      = abortCallback;
    cparams.abort_callback_data = s;

    s->ctx = llama_init_from_model(model, cparams);
    if (!s->ctx) {
        LOGE("llama_init_from_model failed");
        // Caller owns the session even on failure.
        return 0;
    }
    s->n_ctx   = static_cast<int>(llama_n_ctx(s->ctx));
    s->n_batch = std::min<int>(kDefaultBatch, s->n_ctx);

    const char* tmpl = llama_model_chat_template(model, nullptr);
    s->tmpl = tmpl ? tmpl : "chatml";

    LOGI("init OK: n_ctx=%d threads=%d model_size=%llu MB template=%s",
         s->n_ctx, nThreads,
         (unsigned long long) (llama_model_size(model) / (1024 * 1024)),
         tmpl ? "gguf" : "chatml(fallback)");
    return reinterpret_cast<jlong>(s);
}

/**
 * Formats [roles]/[contents] (contents as UTF-8 bytes) with the model chat
 * template and generates the assistant reply. Returns UTF-8 bytes.
 * If the prompt does not fit, the oldest non-system messages are dropped.
 */
JNIEXPORT jbyteArray JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_generate(
    JNIEnv* env, jobject /*this*/, jlong handle, jobjectArray jRoles, jobjectArray jContents,
    jint maxNewTokens, jfloat temperature, jint seed) {
    auto* s = reinterpret_cast<LlamaSession*>(handle);
    if (!s || !s->ctx) { throwIllegalState(env, "Model not loaded"); return nullptr; }
    if (s->cancel.load()) { throwIllegalState(env, "Cancelled"); return nullptr; }

    const jsize n = env->GetArrayLength(jRoles);
    if (n != env->GetArrayLength(jContents) || n == 0) {
        throwIllegalState(env, "roles/contents size mismatch or empty");
        return nullptr;
    }
    std::vector<std::string> roles, contents;
    roles.reserve(static_cast<size_t>(n));
    contents.reserve(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) {
        auto r = static_cast<jstring>(env->GetObjectArrayElement(jRoles, i));
        auto c = static_cast<jbyteArray>(env->GetObjectArrayElement(jContents, i));
        roles.push_back(jstringToStd(env, r));
        contents.push_back(jbytesToStd(env, c));
        env->DeleteLocalRef(r);
        env->DeleteLocalRef(c);
    }

    const int maxNew  = std::max(1, (int) maxNewTokens);
    const int budget  = s->n_ctx - maxNew - 8;
    if (budget <= 16) { throwIllegalState(env, "Context too small for maxNewTokens"); return nullptr; }

    // Build prompt; drop oldest non-system messages until it fits.
    const bool hasSystem = roles[0] == "system";
    size_t firstDroppable = hasSystem ? 1 : 0;
    std::vector<llama_token> promptTokens;
    for (;;) {
        std::vector<llama_chat_message> msgs;
        if (hasSystem) msgs.push_back({roles[0].c_str(), contents[0].c_str()});
        for (size_t i = firstDroppable; i < roles.size(); ++i) {
            if (hasSystem && i == 0) continue;
            msgs.push_back({roles[i].c_str(), contents[i].c_str()});
        }
        const std::string prompt = applyTemplate(*s, msgs);
        if (prompt.empty()) { throwIllegalState(env, "Chat template could not be applied"); return nullptr; }
        promptTokens = tokenize(*s, prompt);
        if (promptTokens.empty()) { throwIllegalState(env, "Tokenization failed"); return nullptr; }
        if ((int) promptTokens.size() <= budget) break;
        if (firstDroppable + 1 >= roles.size()) {
            throwIllegalState(env, "Prompt too long for context (" +
                              std::to_string(promptTokens.size()) + " tokens)");
            return nullptr;
        }
        ++firstDroppable;
        LOGW("prompt %zu tokens > budget %d, dropping oldest message", promptTokens.size(), budget);
    }

    llama_memory_t mem = llama_get_memory(s->ctx);

    // Prefix caching: keep the KV entries shared with the previous request.
    size_t nKeep = 0;
    while (nKeep < s->cached.size() && nKeep < promptTokens.size() &&
           s->cached[nKeep] == promptTokens[nKeep]) {
        ++nKeep;
    }
    if (nKeep >= promptTokens.size()) nKeep = promptTokens.size() - 1;  // need logits for the last token
    if (nKeep == 0 || !llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(nKeep), -1)) {
        llama_memory_clear(mem, true);
        nKeep = 0;
    }
    s->cached.clear();  // invalid until the decode below succeeds

    llama_batch_ext* batch = llama_batch_ext_init(s->ctx);
    if (!batch) {
        llama_memory_clear(mem, true);
        throwIllegalState(env, "llama_batch_ext_init failed");
        return nullptr;
    }

    const std::vector<llama_token> rest(promptTokens.begin() + static_cast<long>(nKeep), promptTokens.end());
    LOGI("generate: prompt=%zu tokens, reused=%zu, to decode=%zu", promptTokens.size(), nKeep, rest.size());
    int rc = decodeTokens(*s, batch, rest, static_cast<llama_pos>(nKeep));
    if (rc != 0) {
        llama_batch_ext_free(batch);
        llama_memory_clear(mem, true);
        if (s->cancel.load()) { throwIllegalState(env, "Cancelled"); return nullptr; }
        throwIllegalState(env, "Prompt decode failed rc=" + std::to_string(rc));
        return nullptr;
    }
    s->cached = promptTokens;

    // Sampler chain: greedy for temperature <= 0, else min_p + temp + dist.
    llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_min_p(0.05f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(
            seed >= 0 ? static_cast<uint32_t>(seed) : LLAMA_DEFAULT_SEED));
    }

    std::string out;
    llama_pos pos = static_cast<llama_pos>(promptTokens.size());
    bool cancelled = false;
    for (int i = 0; i < maxNew; ++i) {
        if (s->cancel.load()) { cancelled = true; break; }
        const llama_token tok = llama_sampler_sample(smpl, s->ctx, -1);
        if (llama_vocab_is_eog(s->vocab, tok)) break;
        out += tokenToPiece(*s, tok);
        if (pos + 1 >= s->n_ctx) break;
        std::vector<llama_token> one{tok};
        rc = decodeTokens(*s, batch, one, pos);
        if (rc != 0) {
            // KV state is uncertain after a failed/aborted decode: drop the cache.
            llama_memory_clear(mem, true);
            s->cached.clear();
            if (s->cancel.load()) { cancelled = true; break; }
            LOGE("decode failed during generation rc=%d", rc);
            break;
        }
        s->cached.push_back(tok);
        ++pos;
    }

    llama_sampler_free(smpl);
    llama_batch_ext_free(batch);

    if (cancelled) { throwIllegalState(env, "Cancelled"); return nullptr; }

    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    if (result && !out.empty()) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()),
                                reinterpret_cast<const jbyte*>(out.data()));
    }
    return result;
}

JNIEXPORT void JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_cancel(JNIEnv* /*env*/, jobject /*this*/, jlong handle) {
    auto* s = reinterpret_cast<LlamaSession*>(handle);
    if (s) s->cancel.store(true);
}

JNIEXPORT void JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_free(JNIEnv* /*env*/, jobject /*this*/, jlong handle) {
    auto* s = reinterpret_cast<LlamaSession*>(handle);
    if (!s) return;
    if (s->ctx)   llama_free(s->ctx);
    if (s->model) llama_model_free(s->model);
    delete s;
    LOGI("free: session released");
}

JNIEXPORT jint JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_getMemoryUsageMb(JNIEnv* /*env*/, jobject /*this*/, jlong handle) {
    auto* s = reinterpret_cast<LlamaSession*>(handle);
    if (!s || !s->model) return 0;
    return static_cast<jint>(llama_model_size(s->model) / (1024 * 1024));
}

JNIEXPORT jboolean JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_cpuSupported(JNIEnv* /*env*/, jobject /*this*/) {
    return cpuSupported() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_mesamanager_native_1app_ai_LlamaJni_systemInfo(JNIEnv* env, jobject /*this*/) {
    if (!cpuSupported()) return env->NewStringUTF("CPU not supported (needs ARMv8.2 dotprod+fp16)");
    ensureBackend();
    return env->NewStringUTF(llama_print_system_info());
}

} // extern "C"
