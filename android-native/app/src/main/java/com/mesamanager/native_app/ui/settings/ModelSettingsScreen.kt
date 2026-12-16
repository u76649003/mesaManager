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
import com.mesamanager.native_app.ai.AISettings
import com.mesamanager.native_app.ai.LocalLlamaProvider
import com.mesamanager.native_app.data.SupabaseClient
import io.github.jan.supabase.auth.auth
import com.mesamanager.native_app.data.repository.DownloadProgress
import com.mesamanager.native_app.data.repository.ModelRepository
import com.mesamanager.native_app.ui.theme.Green800
import com.mesamanager.native_app.ui.theme.Stone50
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

// ── ViewModel ─────────────────────────────────────────────────────────────────

class ModelSettingsViewModel(app: Application) : AndroidViewModel(app) {

    private val userId   = SupabaseClient.client.auth.currentUserOrNull()?.id
    val settings         = AISettings(app.applicationContext, userId)
    val modelRepo        = ModelRepository(app.applicationContext)
    val localProvider    = LocalLlamaProvider(app.applicationContext, settings)

    val downloadProgress = MutableStateFlow<DownloadProgress?>(null)
    val isDownloading    = MutableStateFlow(false)
    val statusMessage    = MutableStateFlow("")
    val modelValid       = MutableStateFlow(false)

    // Editable fields (backed by SharedPreferences)
    var ollamaUrl      by mutableStateOf(settings.ollamaUrl)
    var ollamaModel    by mutableStateOf(settings.ollamaModel)
    var ollamaEnabled  by mutableStateOf(settings.ollamaEnabled)
    var localEnabled   by mutableStateOf(settings.localModelEnabled)
    var assistantName  by mutableStateOf(settings.assistantName)

    init {
        viewModelScope.launch {
            modelValid.value = modelRepo.validateModel(settings.localModelFileName)
            statusMessage.value = if (modelValid.value) "Modelo disponible" else
                if (localProvider.isModelDownloaded()) "Modelo incompleto o inválido" else "Modelo no descargado"
        }
    }

    fun saveOllamaSettings() {
        settings.ollamaUrl     = ollamaUrl
        settings.ollamaModel   = ollamaModel
        settings.ollamaEnabled = ollamaEnabled
    }

    fun saveLocalSettings() {
        settings.localModelEnabled = localEnabled
    }

    fun saveAssistantName() {
        settings.assistantName = assistantName
    }

    fun downloadModel() {
        if (isDownloading.value) return
        viewModelScope.launch {
            isDownloading.value = true
            modelRepo.download(
                url = AISettings.DEFAULT_MODEL_URL,
                fileName = settings.localModelFileName,
                expectedSize = AISettings.DEFAULT_MODEL_SIZE_BYTES,
            ).collect { progress ->
                downloadProgress.value = progress
                when (progress) {
                    is DownloadProgress.Downloading ->
                        statusMessage.value = "Descargando… ${progress.percent}%"
                    is DownloadProgress.Validating ->
                        statusMessage.value = "Validando…"
                    is DownloadProgress.Complete -> {
                        statusMessage.value = "Modelo listo"
                        modelValid.value = true
                        isDownloading.value = false
                    }
                    is DownloadProgress.Failed -> {
                        statusMessage.value = "Error: ${progress.reason}"
                        isDownloading.value = false
                    }
                }
            }
        }
    }

    fun deleteModel() {
        modelRepo.deleteModel(settings.localModelFileName)
        modelValid.value = false
        statusMessage.value = "Modelo eliminado"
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

                Spacer(Modifier.height(4.dp))
                Text("Modelo: ${vm.settings.localModelFileName}", fontSize = 12.sp, color = Color(0xFF78716C))
                Text("Espacio libre: ${freeSpaceGb}GB", fontSize = 12.sp, color = Color(0xFF78716C))
                Text("Motor: llama.cpp (NDK pendiente)", fontSize = 12.sp, color = Color(0xFF78716C))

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
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!modelValid) {
                            Button(
                                onClick = { vm.downloadModel() },
                                colors = ButtonDefaults.buttonColors(containerColor = Green800),
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Descargar modelo (~1.1 GB)")
                            }
                        } else {
                            OutlinedButton(onClick = { vm.deleteModel() }) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Eliminar modelo")
                            }
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    "⚠️ La biblioteca nativa llama.cpp aún no está compilada. " +
                    "Una vez compilada con NDK, la IA funcionará completamente sin conexión.",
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

            // ── Asistente de voz card ─────────────────────────────────────────
            SectionCard(title = "Asistente de voz") {
                OutlinedTextField(
                    value = vm.assistantName,
                    onValueChange = { vm.assistantName = it },
                    label = { Text("Nombre del asistente") },
                    placeholder = { Text(AISettings.DEFAULT_ASSISTANT_NAME) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Di \"ey ${vm.assistantName.ifBlank { AISettings.DEFAULT_ASSISTANT_NAME }}\" para activar el asistente. " +
                    "Esta preferencia se guarda por usuario.",
                    fontSize = 11.sp, color = Color(0xFF78716C),
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { vm.saveAssistantName() },
                    colors = ButtonDefaults.buttonColors(containerColor = Green800),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text("Guardar")
                }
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
