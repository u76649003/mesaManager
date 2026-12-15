package com.mesamanager.native_app.ui.hablar

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.ui.theme.Green800
import com.mesamanager.native_app.ui.theme.Stone50
import com.mesamanager.native_app.ui.theme.Stone500
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

// AI provider status chip colours
private val providerColor = mapOf(
    "LOCAL_LLAMA"    to Color(0xFF16A34A),
    "GEMINI"         to Color(0xFF7C3AED),
    "OLLAMA"         to Color(0xFF2563EB),
    "NLP_LOCAL"      to Color(0xFF0D9488),
    "FALLBACK_REGEX" to Color(0xFFD97706),
    "UNAVAILABLE"    to Color(0xFF9CA3AF),
    "UNKNOWN"        to Color(0xFF9CA3AF),
)

// ── Shared voice FAB used in ServiceScreen ────────────────────────────────────

@Composable
fun VoiceFab(
    vm: HablarViewModel,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
) {
    val context = LocalContext.current
    val mode by vm.mode.collectAsState()
    var hasPermission by remember { mutableStateOf(false) }

    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rms: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(e: Int) {
                    when (e) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> vm.onRecognitionError()
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                            sr.cancel()
                            vm.onRecognitionError()
                        }
                        else -> vm.onRecognitionError()
                    }
                }
                override fun onResults(r: Bundle?) {
                    val text = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                    vm.onCommandReceived(text)
                }
                override fun onPartialResults(r: Bundle?) {
                    vm.onPartialResult(r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: "")
                }
                override fun onEvent(t: Int, p: Bundle?) {}
            })
            sr
        } else null
    }

    fun buildIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale("es", "ES").toString())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
    }

    fun startListening() {
        if (hasPermission && mode == VoiceMode.IDLE) {
            recognizer?.stopListening()   // safety: cancel any lingering session first
            vm.onStartListening()
            recognizer?.startListening(buildIntent())
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        if (granted) startListening()
    }

    LaunchedEffect(Unit) {
        hasPermission = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    // Auto-start listening when screen opens (once permission confirmed)
    LaunchedEffect(hasPermission) {
        if (hasPermission) {
            delay(500) // dar tiempo al TTS a iniciarse
            startListening()
        }
    }

    // Stop recognizer while processing/speaking to prevent self-listening
    LaunchedEffect(mode) {
        when (mode) {
            VoiceMode.PROCESSING, VoiceMode.SPEAKING -> recognizer?.stopListening()
            VoiceMode.IDLE -> {
                // Brief pause before restarting so TTS audio tail doesn't get captured
                kotlinx.coroutines.delay(800)
                startListening()
            }
            VoiceMode.LISTENING -> { /* already listening */ }
        }
    }

    DisposableEffect(Unit) {
        onDispose { recognizer?.stopListening(); recognizer?.destroy() }
    }

    // Pulse animation
    val pulse = rememberInfiniteTransition(label = "pulse")
    val pulseScale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = if (mode == VoiceMode.LISTENING) 1.2f else 1f,
        animationSpec = infiniteRepeatable(tween(600, easing = EaseInOut), RepeatMode.Reverse),
        label = "ps",
    )

    val fabColor = when (mode) {
        VoiceMode.LISTENING  -> Color(0xFF16A34A)
        VoiceMode.PROCESSING -> Color(0xFF4B5563)
        VoiceMode.SPEAKING   -> Color(0xFF1D4ED8)
        VoiceMode.IDLE       -> if (hasPermission) Green800 else Color(0xFF9CA3AF)
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        // Pulse ring
        if (mode == VoiceMode.LISTENING) {
            Box(
                modifier = Modifier
                    .scale(pulseScale * 1.5f)
                    .size(size)
                    .clip(CircleShape)
                    .background(Green800.copy(alpha = 0.18f)),
            )
        }
        FloatingActionButton(
            onClick = {
                if (!hasPermission) permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                else if (mode == VoiceMode.IDLE) startListening()
            },
            containerColor = fabColor,
            contentColor = Color.White,
            modifier = Modifier
                .scale(if (mode == VoiceMode.LISTENING) pulseScale else 1f)
                .size(size),
            shape = CircleShape,
        ) {
            if (mode == VoiceMode.PROCESSING) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
            } else {
                Icon(
                    if (hasPermission) Icons.Default.Mic else Icons.Default.MicOff,
                    contentDescription = "Micrófono",
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

// ── Full Hablar screen (chat history + mic) ───────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HablarScreen(
    vm: HablarViewModel = viewModel(),
    onOpenSettings: (() -> Unit)? = null,
) {
    val mode           by vm.mode.collectAsState()
    val partialText    by vm.partialText.collectAsState()
    val messages       by vm.messages.collectAsState()
    val aiStatus       by vm.aiProviderStatus.collectAsState()
    val listState      = rememberLazyListState()
    val scope          = rememberCoroutineScope()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) scope.launch { listState.animateScrollToItem(messages.size - 1) }
    }

    val providerLabel = when (aiStatus.name) {
        "LOCAL_LLAMA"    -> "IA local"
        "GEMINI"         -> "Gemini"
        "OLLAMA"         -> "Ollama"
        "NLP_LOCAL"      -> "Asistente"
        "FALLBACK_REGEX" -> "Básico"
        "UNAVAILABLE"    -> "Sin IA"
        else             -> "..."
    }
    val chipColor = providerColor[aiStatus.name] ?: Color(0xFF9CA3AF)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Asistente de voz", fontWeight = FontWeight.Bold, color = Color.White) },
                actions = {
                    // AI provider status chip
                    Surface(
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        color = chipColor.copy(alpha = 0.18f),
                        modifier = Modifier.padding(end = 4.dp),
                    ) {
                        Text(
                            providerLabel,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    if (onOpenSettings != null) {
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Default.Settings, contentDescription = "Config IA", tint = Color.White)
                        }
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
                .padding(innerPadding),
        ) {
            // Chat history
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (messages.isEmpty()) {
                    item {
                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                                Text("Habla directamente", color = Stone500, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                Spacer(Modifier.height(4.dp))
                                Text("El micrófono está siempre activo", color = Stone500, fontSize = 13.sp)
                                Spacer(Modifier.height(16.dp))
                                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFF0FDF4)), shape = RoundedCornerShape(12.dp)) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Text("Puedes decir:", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Green800)
                                        Spacer(Modifier.height(6.dp))
                                        Text("• «Mesas libres»", fontSize = 13.sp)
                                        Text("• «Cuántas reservas hay hoy»", fontSize = 13.sp)
                                        Text("• «Reserva para Pedro para 4 personas a las 21»", fontSize = 13.sp)
                                        Text("• «Resumen del servicio»", fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                items(messages) { msg ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (msg.isUser) Arrangement.End else Arrangement.Start,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(
                                topStart = 16.dp, topEnd = 16.dp,
                                bottomStart = if (msg.isUser) 16.dp else 4.dp,
                                bottomEnd = if (msg.isUser) 4.dp else 16.dp,
                            ),
                            color = if (msg.isUser) Green800 else Color.White,
                            shadowElevation = 1.dp,
                            modifier = Modifier.widthIn(max = 280.dp),
                        ) {
                            Text(
                                msg.text,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                color = if (msg.isUser) Color.White else Color(0xFF1C1917),
                                fontSize = 14.sp,
                            )
                        }
                    }
                }

                if (partialText.isNotBlank()) {
                    item {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            Surface(
                                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp),
                                color = Green800.copy(alpha = 0.4f),
                                modifier = Modifier.widthIn(max = 280.dp),
                            ) {
                                Text(
                                    partialText,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 14.sp,
                                )
                            }
                        }
                    }
                }
            }

            // Status + mic
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .padding(vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = when (mode) {
                        VoiceMode.IDLE       -> "Iniciando escucha…"
                        VoiceMode.LISTENING  -> "Escuchando…"
                        VoiceMode.PROCESSING -> "Procesando…"
                        VoiceMode.SPEAKING   -> "Respondiendo…"
                    },
                    color = when (mode) {
                        VoiceMode.LISTENING  -> Green800
                        VoiceMode.SPEAKING   -> Color(0xFF1D4ED8)
                        VoiceMode.PROCESSING -> Color(0xFF4B5563)
                        else -> Stone500
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(16.dp))
                VoiceFab(vm = vm, size = 72.dp)
            }
        }
    }
}
