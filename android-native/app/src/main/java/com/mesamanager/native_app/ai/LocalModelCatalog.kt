package com.mesamanager.native_app.ai

/**
 * GGUF models known to work with the on-device llama.cpp provider.
 * sha256 / sizeBytes come from the Hugging Face LFS metadata (X-Linked-ETag /
 * X-Linked-Size) and are verified after download.
 */
data class LocalModelSpec(
    val id: String,
    val displayName: String,
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    val recommendedContext: Int,
    val notes: String,
)

object LocalModelCatalog {

    /** Small & fast — default for tests and low-end devices (~0.5 GB, ~0.8 GB RAM). */
    val QWEN25_05B = LocalModelSpec(
        id = "qwen2.5-0.5b-q4km",
        displayName = "Qwen2.5 0.5B Instruct (Q4_K_M)",
        fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
        url = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        sizeBytes = 491_400_032L,
        sha256 = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
        recommendedContext = 2048,
        notes = "Rápido, español aceptable. Recomendado para pruebas.",
    )

    /** Better Spanish and tool calling (~1.1 GB, ~1.5 GB RAM). */
    val QWEN25_15B = LocalModelSpec(
        id = "qwen2.5-1.5b-q4km",
        displayName = "Qwen2.5 1.5B Instruct (Q4_K_M)",
        fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        url = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        sizeBytes = 1_117_320_736L,
        sha256 = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
        recommendedContext = 2048,
        notes = "Mejor calidad. Requiere móvil con ≥4 GB de RAM.",
    )

    /** TinyLlama — English-centric, kept for comparison / benchmarking. */
    val TINYLLAMA_11B = LocalModelSpec(
        id = "tinyllama-1.1b-q4km",
        displayName = "TinyLlama 1.1B Chat (Q4_K_M)",
        fileName = "tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf",
        url = "https://huggingface.co/TheBloke/TinyLlama-1.1B-Chat-v1.0-GGUF/resolve/main/tinyllama-1.1b-chat-v1.0.Q4_K_M.gguf",
        sizeBytes = 668_788_096L,
        sha256 = "9fecc3b3cd76bba89d504f29b616eedf7da85b96540e490ca5824d3f7d2776a0",
        recommendedContext = 2048,
        notes = "Solo para pruebas; su español es limitado.",
    )

    val ALL: List<LocalModelSpec> = listOf(QWEN25_05B, QWEN25_15B, TINYLLAMA_11B)

    val DEFAULT: LocalModelSpec = QWEN25_05B

    fun byFileName(fileName: String): LocalModelSpec? = ALL.firstOrNull { it.fileName == fileName }
}
