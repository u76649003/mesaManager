package com.mesamanager.native_app.ui.settings

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.ai.AIMessage
import com.mesamanager.native_app.ai.AIRequest
import com.mesamanager.native_app.ai.AIResponse
import com.mesamanager.native_app.ai.AISettings
import com.mesamanager.native_app.ai.LlamaJni
import com.mesamanager.native_app.ai.LocalLlamaProvider
import com.mesamanager.native_app.ai.LocalModelCatalog
import com.mesamanager.native_app.ai.LocalModelSpec
import com.mesamanager.native_app.data.repository.DownloadProgress
import com.mesamanager.native_app.data.repository.ModelRepository
import com.mesamanager.native_app.ui.theme.Green800
import com.mesamanager.native_app.ui.theme.Stone50
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ── ViewModel ─────────────────────────────────────────────────────────────────

class ModelSettingsViewModel(app: Application) : AndroidViewModel(app) {

    val settings     = AISettings(app.applicationContext)
    val modelRepo    = ModelRepository(app.applicationContext)
    val localProvider = LocalLlamaProvider(app.applicationContext, settings)

    val downloadProgress = MutableStateFlow<DownloadProgress?>(null)
    val isDownloading    = MutableStateFlow(false)
    val statusMessage    = MutableStateFlow("")
    val modelValid       = MutableStateFlow(false)
    val nativeAvailable  = MutableStateFlow(false)
    val testResult       = MutableStateFlow<String?>(null)
    val isTesting        = MutableStateFlow(false)

    // Editable fields (backed by SharedPreferences)
    var ollamaUrl     by mutableStateOf(settings.ollamaUrl)
    var ollamaModel   by mutableStateOf(settings.ollamaModel)
    var ollamaEnabled by mutableStateOf(settings.ollamaEnabled)
    var localEnabled  by mutableStateOf(settings.localModelEnabled)
    var selectedModel by mutableStateOf(
        LocalModelCatalog.byFileName(settings.localModelFileName) ?: LocalModelCatalog.DEFAULT
    )

    private var downloadJob: Job? = null

    init {
        viewModelScope.launch {
            nativeAvailable.value = withContext(Dispatchers.IO) { LlamaJni.tryLoad() }
            refreshModelStatus()
        }
    }

    private suspend fun refreshModelStatus() {
        val file = selectedModel.fileName
        modelValid.value = modelRepo.validateModel(file)
        val partialMb = modelRepo.partialBytes(file) / (1024 * 1024)
        statusMessage.value = when {
            modelValid.value -> "Modelo disponible"
            partialMb > 0 -> "Descarga interrumpida ($partialMb MB) — se reanudará"
            localProvider.isModelDownloaded() -> "Modelo incompleto o inválido"
            else -> "Modelo no descargado"
        }
    }

    fun selectModel(spec: LocalModelSpec) {
        if (isDownloading.value) return
        selectedModel = spec
        settings.localModelFileName = spec.fileName
        testResult.value = null
        viewModelScope.launch { refreshModelStatus() }
    }

    fun saveOllamaSettings() {
        settings.ollamaUrl     = ollamaUrl
        settings.ollamaModel   = ollamaModel
        settings.ollamaEnabled = ollamaEnabled
    }

    fun saveLocalSettings() {
        settings.localModelEnabled = localEnabled
    }

    fun downloadModel() {
        if (isDownloading.value) return
        val spec = selectedModel
        if (!modelRepo.hasEnoughSpace(spec.sizeBytes - modelRepo.partialBytes(spec.fileName))) {
            statusMessage.value = "Espacio insuficiente (${spec.sizeBytes / (1024 * 1024)} MB necesarios)"
            return
        }
        downloadJob = viewModelScope.launch {
            isDownloading.value = true
            try {
                modelRepo.download(
                    url = spec.url,
                    fileName = spec.fileName,
                    expectedSize = spec.sizeBytes,
                    sha256 = spec.sha256,
                ).collect { progress ->
                    downloadProgress.value = progress
                    when (progress) {
                        is DownloadProgress.Downloading ->
                            statusMessage.value = "Descargando… ${progress.percent}%"
                        is DownloadProgress.Validating ->
                            statusMessage.value = "Verificando integridad (SHA-256)…"
                        is DownloadProgress.Complete -> {
                            statusMessage.value = "Modelo listo — la IA funciona sin conexión"
                            modelValid.value = true
                            settings.localModelEnabled = true
                            localEnabled = true
                        }
                        is DownloadProgress.Failed ->
                            statusMessage.value = "Error: ${progress.reason}"
                    }
                }
            } finally {
                isDownloading.value = false
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        statusMessage.value = "Descarga pausada — pulsa Descargar para reanudar"
    }

    fun deleteModel() {
        viewModelScope.launch {
            localProvider.unloadModel()
            modelRepo.deleteModel(selectedModel.fileName)
            modelValid.value = false
            testResult.value = null
            statusMessage.value = "Modelo eliminado"
        }
    }

    /** Runs one short offline prompt to verify the native engine + model end-to-end. */
    fun testModel() {
        if (isTesting.value) return
        viewModelScope.launch {
            isTesting.value = true
            testResult.value = "Cargando modelo…"
            try {
                val t0 = System.currentTimeMillis()
                if (!localProvider.loadModel()) {
                    testResult.value = "No se pudo cargar el modelo"
                    return@launch
                }
                val loadMs = System.currentTimeMillis() - t0
                val t1 = System.currentTimeMillis()
                val response = localProvider.chat(
                    AIRequest(
                        messages = listOf(
                            AIMessage("system", "Eres el asistente de un restaurante. Responde en español, en una frase."),
                            AIMessage("user", "Saluda al camarero."),
                        ),
                        maxTokens = 48,
                    )
                )
                val genMs = System.currentTimeMillis() - t1
                testResult.value = when (response) {
                    is AIResponse.Text -> "«${response.content}»\nCarga ${loadMs} ms · respuesta ${genMs} ms · ${localProvider.getMemoryUsageMb()} MB"
                    is AIResponse.ToolCall -> "Llamada a herramienta: ${response.call.name} (${genMs} ms)"
                    is AIResponse.Error -> "Error: ${response.message}"
                }
            } finally {
                // Free RAM: the voice screen keeps its own instance loaded.
                localProvider.unloadModel()
                isTesting.value = false
            }
        }
    }

    override fun onCleared() {
        localProvider.cancel()
        super.onCleared()
    }
}

// ── Screen ────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSettingsScreen(
    onBack: () -> Unit,
    vm: ModelSettingsViewModel = viewModel(),
) {
    val downloadProgress by vm.downloadProgress.collectAsState()
    val isDownloading    by vm.isDownloading.collectAsState()
    val statusMessage    by vm.statusMessage.collectAsState()
    val modelValid       by vm.modelValid.collectAsState()
    val nativeAvailable  by vm.nativeAvailable.collectAsState()
    val testResult       by vm.testResult.collectAsState()
    val isTesting        by vm.isTesting.collectAsState()
    val freeSpaceGb      = vm.modelRepo.getFreeSpaceBytes() / (1024 * 1024 * 1024)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Asistente IA", fontWeight = FontWeight.Bold, color = Color.White) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
            )
        },
        containerColor = Stone50,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── Local model card ──────────────────────────────────────────────
            SectionCard(title = "IA Local (en dispositivo)") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Usar IA local", modifier = Modifier.weight(1f))
                    Switch(checked = vm.localEnabled, onCheckedChange = { vm.localEnabled = it; vm.saveLocalSettings() })
                }

                Spacer(Modifier.height(8.dp))

                // Status row
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        if (modelValid) Icons.Default.CheckCircle else Icons.Default.Warning,
                        contentDescription = null,
                        tint = if (modelValid) Color(0xFF16A34A) else Color(0xFFD97706),
                        modifier = Modifier.size(20.dp),
                    )
                    Text(statusMessage, fontSize = 13.sp, color = if (modelValid) Color(0xFF16A34A) else Color(0xFF78716C))
                }

                Spacer(Modifier.height(8.dp))
                Text("Modelo", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF44403C))
                LocalModelCatalog.ALL.forEach { spec ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        RadioButton(
                            selected = vm.selectedModel.id == spec.id,
                            onClick = { vm.selectModel(spec) },
                            enabled = !isDownloading && !isTesting,
                        )
                        Column(Modifier.weight(1f)) {
                            Text("${spec.displayName} · ${spec.sizeBytes / (1024 * 1024)} MB", fontSize = 13.sp)
                            Text(spec.notes, fontSize = 11.sp, color = Color(0xFF78716C))
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text("Espacio libre: ${freeSpaceGb}GB", fontSize = 12.sp, color = Color(0xFF78716C))
                Text(
                    if (nativeAvailable) "Motor: llama.cpp (NDK) disponible"
                    else "Motor: llama.cpp no disponible para esta CPU (${android.os.Build.SUPPORTED_ABIS.firstOrNull()})",
                    fontSize = 12.sp,
                    color = if (nativeAvailable) Color(0xFF16A34A) else Color(0xFFD97706),
                )

                Spacer(Modifier.height(8.dp))

                if (isDownloading) {
                    val progress = downloadProgress
                    if (progress is DownloadProgress.Downloading) {
                        LinearProgressIndicator(
                            progress = { progress.percent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                            color = Green800,
                        )
                        Text("${progress.bytesDownloaded / (1024 * 1024)} MB / ${progress.totalBytes / (1024 * 1024)} MB",
                            fontSize = 11.sp, color = Color(0xFF78716C))
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Green800)
                    }
                    TextButton(onClick = { vm.cancelDownload() }) { Text("Pausar descarga") }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!modelValid) {
                            Button(
                                onClick = { vm.downloadModel() },
                                colors = ButtonDefaults.buttonColors(containerColor = Green800),
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Descargar (${vm.selectedModel.sizeBytes / (1024 * 1024)} MB)")
                            }
                        } else {
                            Button(
                                onClick = { vm.testModel() },
                                enabled = nativeAvailable && !isTesting,
                                colors = ButtonDefaults.buttonColors(containerColor = Green800),
                            ) {
                                Text(if (isTesting) "Probando…" else "Probar modelo")
                            }
                            OutlinedButton(onClick = { vm.deleteModel() }, enabled = !isTesting) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Eliminar")
                            }
                        }
                    }
                }

                testResult?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, fontSize = 12.sp, color = Color(0xFF44403C))
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    "La descarga se hace una sola vez (Wi-Fi recomendado). Después, la IA " +
                    "funciona completamente sin conexión en el dispositivo.",
                    fontSize = 11.sp, color = Color(0xFF78716C),
                )
            }

            // ── Ollama card ───────────────────────────────────────────────────
            SectionCard(title = "Ollama (servidor en red)") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Usar Ollama", modifier = Modifier.weight(1f))
                    Switch(checked = vm.ollamaEnabled, onCheckedChange = { vm.ollamaEnabled = it; vm.saveOllamaSettings() })
                }

                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = vm.ollamaUrl,
                    onValueChange = { vm.ollamaUrl = it },
                    label = { Text("URL del servidor") },
                    placeholder = { Text("http://192.168.1.X:11434") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                Spacer(Modifier.height(8.dp))

                OutlinedTextField(
                    value = vm.ollamaModel,
                    onValueChange = { vm.ollamaModel = it },
                    label = { Text("Modelo") },
                    placeholder = { Text("qwen2.5:1.5b") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                Spacer(Modifier.height(8.dp))

                Button(
                    onClick = { vm.saveOllamaSettings() },
                    colors = ButtonDefaults.buttonColors(containerColor = Green800),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text("Guardar")
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    "Desde un dispositivo físico, usa la IP de tu PC (no localhost). " +
                    "Ejemplo: http://192.168.1.100:11434",
                    fontSize = 11.sp, color = Color(0xFF78716C),
                )
            }

            // ── Info card ─────────────────────────────────────────────────────
            SectionCard(title = "Prioridad de proveedor") {
                Text(
                    "1. IA local (llama.cpp) — funciona sin conexión\n" +
                    "2. Ollama — necesita red local\n" +
                    "3. NLP básico — siempre disponible",
                    fontSize = 13.sp, lineHeight = 20.sp,
                )
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = Color(0xFF1C1917))
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}
