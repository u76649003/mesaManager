import java.net.URI
import java.security.MessageDigest

/*
 * Play Asset Delivery pack with the on-device assistant model (Qwen2.5 0.5B Instruct, GGUF Q4_K_M).
 *
 * - Play Store (flavor "play", .aab): this pack is delivered as fast-follow right after install.
 *   The app reads it from AssetPackManager.getPackLocation("ai_model").assetsPath().
 * - Direct APK (flavor "direct"): the app module adds this same assets dir to the APK.
 *
 * The 469 MB GGUF is not committed: `:ai_model:fetchAiModel` downloads it and verifies the
 * SHA-256. Release builds depend on that task (see app/build.gradle.kts).
 */
plugins {
    id("com.android.asset-pack")
}

assetPack {
    packName.set("ai_model")
    dynamicDelivery {
        deliveryType.set("fast-follow")
    }
}

// Keep in sync with AssistantModel.kt
val modelFileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf"
val modelUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/$modelFileName"
val modelSha256 = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db"
val modelSize = 491_400_032L

tasks.register("fetchAiModel") {
    group = "mesamanager"
    description = "Downloads and verifies the assistant GGUF into the ai_model asset pack."
    val target = layout.projectDirectory.file("src/main/assets/models/$modelFileName").asFile
    outputs.file(target)
    onlyIf { !(target.exists() && target.length() == modelSize) }
    doLast {
        target.parentFile.mkdirs()
        val part = File(target.parentFile, "$modelFileName.part")
        logger.lifecycle("Downloading $modelUrl")
        URI(modelUrl).toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it, 1 shl 20) } }
        val digest = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        if (part.length() != modelSize || sha != modelSha256) {
            part.delete()
            throw GradleException("AI model verification failed (size=${part.length()}, sha256=$sha)")
        }
        if (!part.renameTo(target)) throw GradleException("Could not move $part to $target")
    }
}
