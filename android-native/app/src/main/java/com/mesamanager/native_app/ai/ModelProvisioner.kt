package com.mesamanager.native_app.ai

import android.content.Context
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.android.play.core.assetpacks.AssetPackManager
import com.google.android.play.core.assetpacks.AssetPackManagerFactory
import com.google.android.play.core.assetpacks.AssetPackState
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener
import com.google.android.play.core.assetpacks.model.AssetPackErrorCode
import com.google.android.play.core.assetpacks.model.AssetPackStatus
import com.mesamanager.native_app.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

private const val TAG = "ModelProvisioner"

/** Where the GGUF the assistant runs on came from (shown in Ajustes → Asistente de voz). */
enum class ModelSource(val label: String) {
    PLAY_ASSET_DELIVERY("Play Asset Delivery"),
    BUNDLED("Incluido en la app"),
    LOCAL_COPY("Copia local"),
}

sealed interface ModelState {
    /** Startup: looking for the model on disk. */
    data object Checking : ModelState

    /** Asset pack downloading / installing, or first-run copy out of the APK. */
    data class Preparing(val percent: Int, val detail: String) : ModelState

    /** Play needs the user to confirm (e.g. download over mobile data). */
    data class NeedsConfirmation(val detail: String) : ModelState

    data class Ready(val file: File, val source: ModelSource, val ggufVersion: Int?) : ModelState

    data class Unavailable(val reason: String, val canRetry: Boolean) : ModelState
}

/**
 * Makes the on-device model file available to llama.cpp (AND-006). No UI download
 * or model selection: the model comes with the installation.
 *
 * Resolution order:
 *  1. flavor "play": the fast-follow asset pack "ai_model" already on disk;
 *  2. a valid copy in noBackupFilesDir/models (first-run copy, or `adb push` in development);
 *  3. flavor "direct": copy the GGUF out of the APK assets once (llama.cpp needs a file path);
 *  4. flavor "play": ask Play to fetch the pack and report progress.
 *
 * Once ready the model is a plain file on internal storage, so it works in airplane mode.
 */
object ModelProvisioner {

    private val _state = MutableStateFlow<ModelState>(ModelState.Checking)
    val state: StateFlow<ModelState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var appContext: Context
    private var resolveJob: Job? = null
    private var padListenerRegistered = false

    private val usesPad get() = BuildConfig.MODEL_DELIVERY == "pad"

    private val padManager: AssetPackManager by lazy { AssetPackManagerFactory.getInstance(appContext) }

    private val padListener = AssetPackStateUpdateListener { state ->
        if (state.name() == AssistantModel.PACK_NAME) onPadState(state)
    }

    /** Idempotent; call from Application.onCreate. */
    @Synchronized
    fun start(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        resolve()
    }

    /** Re-runs resolution after a failure (retry button). */
    @Synchronized
    fun retry() {
        if (!::appContext.isInitialized) return
        resolve()
    }

    fun currentModelFile(): File? = (_state.value as? ModelState.Ready)?.file

    /** Shows Play's dialog when the pack is waiting for Wi-Fi / user confirmation. */
    fun showConfirmation(launcher: ActivityResultLauncher<IntentSenderRequest>) {
        if (usesPad) padManager.showConfirmationDialog(launcher)
    }

    private fun localCopy(): File = File(appContext.noBackupFilesDir, AssistantModel.ASSET_PATH)

    private fun resolve() {
        if (resolveJob?.isActive == true) return
        resolveJob = scope.launch {
            _state.value = ModelState.Checking
            if (usesPad) padModelFile()?.let { file ->
                ready(file, ModelSource.PLAY_ASSET_DELIVERY); return@launch
            }
            val copy = localCopy()
            if (AssistantModel.isValidModelFile(copy)) {
                ready(copy, if (usesPad) ModelSource.LOCAL_COPY else ModelSource.BUNDLED); return@launch
            }
            if (hasBundledAsset()) {
                copyBundledAsset(copy); return@launch
            }
            if (usesPad) {
                startPadFetch()
            } else {
                _state.value = ModelState.Unavailable("Esta instalación no incluye el modelo del asistente.", false)
            }
        }
    }

    private fun ready(file: File, source: ModelSource) {
        Log.i(TAG, "Model ready (${source.name})")
        _state.value = ModelState.Ready(file, source, AssistantModel.readGgufVersion(file))
    }

    // ── Bundled in the APK (flavor "direct") ─────────────────────────────────

    private fun hasBundledAsset(): Boolean = try {
        appContext.assets.open(AssistantModel.ASSET_PATH).close(); true
    } catch (_: IOException) {
        false
    }

    private fun copyBundledAsset(target: File) {
        target.parentFile?.mkdirs()
        val needed = AssistantModel.SIZE_BYTES + 32L * 1024 * 1024
        if (target.parentFile!!.usableSpace < needed) {
            _state.value = ModelState.Unavailable(
                "No hay espacio suficiente: el asistente necesita ${AssistantModel.formatSize()} libres.", true,
            )
            return
        }
        val part = File(target.parentFile, "${target.name}.part")
        try {
            _state.value = ModelState.Preparing(0, "Instalando el modelo")
            appContext.assets.open(AssistantModel.ASSET_PATH).use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(1 shl 20)
                    var copied = 0L
                    var lastPercent = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        copied += n
                        val percent = (copied * 100 / AssistantModel.SIZE_BYTES).toInt().coerceAtMost(99)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            _state.value = ModelState.Preparing(percent, "Instalando el modelo")
                        }
                    }
                }
            }
            if (!AssistantModel.isValidModelFile(part) || !part.renameTo(target)) {
                part.delete()
                _state.value = ModelState.Unavailable("El modelo incluido en la app está dañado.", true)
                return
            }
            ready(target, ModelSource.BUNDLED)
        } catch (e: IOException) {
            part.delete()
            Log.w(TAG, "Bundled model copy failed", e)
            _state.value = ModelState.Unavailable("No se pudo preparar el asistente.", true)
        }
    }

    // ── Play Asset Delivery (flavor "play") ──────────────────────────────────

    private fun padModelFile(): File? {
        val location = padManager.getPackLocation(AssistantModel.PACK_NAME) ?: return null
        val assets = location.assetsPath() ?: return null
        return File(assets, AssistantModel.ASSET_PATH).takeIf { AssistantModel.isValidModelFile(it) }
    }

    private fun startPadFetch() {
        if (!padListenerRegistered) {
            padManager.registerListener(padListener)
            padListenerRegistered = true
        }
        _state.value = ModelState.Preparing(0, "Descargando el asistente")
        padManager.fetch(listOf(AssistantModel.PACK_NAME))
            .addOnSuccessListener { states -> states.packStates()[AssistantModel.PACK_NAME]?.let(::onPadState) }
            .addOnFailureListener { e ->
                Log.w(TAG, "Asset pack fetch failed", e)
                // Sideloaded "play" build (not installed from Play) — nothing else to try.
                if (_state.value !is ModelState.Ready) {
                    _state.value = ModelState.Unavailable(
                        "No se pudo descargar el asistente. Instala la app desde Google Play.", true,
                    )
                }
            }
    }

    private fun onPadState(state: AssetPackState) {
        when (state.status()) {
            AssetPackStatus.PENDING ->
                _state.value = ModelState.Preparing(0, "En cola de descarga")
            AssetPackStatus.DOWNLOADING -> {
                val total = state.totalBytesToDownload().takeIf { it > 0 } ?: AssistantModel.SIZE_BYTES
                val percent = (state.bytesDownloaded() * 90 / total).toInt().coerceIn(0, 90)
                _state.value = ModelState.Preparing(percent, "Descargando el asistente")
            }
            AssetPackStatus.TRANSFERRING ->
                _state.value = ModelState.Preparing(
                    90 + state.transferProgressPercentage() / 10, "Instalando el asistente",
                )
            AssetPackStatus.COMPLETED -> {
                val file = padModelFile()
                if (file != null) {
                    ready(file, ModelSource.PLAY_ASSET_DELIVERY)
                } else {
                    _state.value = ModelState.Unavailable("El paquete del asistente está incompleto.", true)
                }
            }
            AssetPackStatus.WAITING_FOR_WIFI ->
                _state.value = ModelState.NeedsConfirmation("Esperando Wi-Fi para descargar el asistente.")
            AssetPackStatus.REQUIRES_USER_CONFIRMATION ->
                _state.value = ModelState.NeedsConfirmation("Google Play necesita tu confirmación para descargar el asistente.")
            AssetPackStatus.FAILED ->
                _state.value = ModelState.Unavailable(padErrorMessage(state.errorCode()), true)
            AssetPackStatus.CANCELED ->
                _state.value = ModelState.Unavailable("La descarga del asistente se canceló.", true)
            else -> Unit // UNKNOWN / NOT_INSTALLED: fetch() already requested it
        }
    }

    private fun padErrorMessage(code: Int): String = when (code) {
        AssetPackErrorCode.NETWORK_ERROR -> "Sin conexión. El asistente se descargará al recuperar la red."
        AssetPackErrorCode.INSUFFICIENT_STORAGE ->
            "No hay espacio suficiente: el asistente necesita ${AssistantModel.formatSize()} libres."
        AssetPackErrorCode.APP_UNAVAILABLE, AssetPackErrorCode.ACCESS_DENIED, AssetPackErrorCode.APP_NOT_OWNED ->
            "Instala la app desde Google Play para descargar el asistente."
        else -> "No se pudo descargar el asistente (código $code)."
    }
}
