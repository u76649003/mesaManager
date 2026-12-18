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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.ai.ModelProvisioner
import com.mesamanager.native_app.ai.ModelState
import com.mesamanager.native_app.ui.theme.Green800
import com.mesamanager.native_app.ui.theme.Stone50
import com.mesamanager.native_app.ui.theme.Stone500
import kotlinx.coroutines.launch
import java.util.Locale

// AI provider status chip colours
private val providerColor = mapOf(
    "LOCAL_LLAMA"    to Color(0xFF16A34A),
    "OLLAMA"         to Color(0xFF2563EB),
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
    val hasPermission by vm.hasMicPermission.collectAsState()
    val currentMode by vm.mode.collectAsState()
    val mode = if (hasPermission) currentMode else VoiceMode.IDLE
    val owner = LocalLifecycleOwner.current
    val session = remember(owner, vm) { VoiceSession(vm::stopVoice) }

    fun buildIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale("es", "ES").toString())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
    }

    fun startListening() {
        if (!hasPermission || vm.mode.value != VoiceMode.IDLE) return
        val token = session.begin() ?: return
        // Application context: an Activity being destroyed unbinds its services
        // itself, which would race the cancel below.
        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(context.applicationContext) }
            .getOrElse { session.stop(); return }
        val close = RecognitionClose(recognizer::cancel, recognizer::stopListening, recognizer::destroy) { delay, dispose ->
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ dispose() }, delay)
        }
        session.closeCapture = close::close
        try {
            vm.onStartListening()
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rms: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(e: Int) {
                    if (close.onError(e)) return
                    if (!session.finishCapture(token)) return
                    if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) vm.hasMicPermission.value = false
                    vm.onRecognitionError()
                }
                override fun onResults(r: Bundle?) {
                    if (!session.finishCapture(token)) return
                    val text = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                    vm.onCommandReceived(text)
                }
                override fun onPartialResults(r: Bundle?) {
                    if (!session.accepts(token)) return
                    vm.onPartialResult(r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: "")
                }
                override fun onEvent(t: Int, p: Bundle?) {}
            })
            recognizer.startListening(buildIntent())
        } catch (_: RuntimeException) {
            session.stop()
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.hasMicPermission.value = granted
    }

    DisposableEffect(owner, session) {
        val observer = LifecycleEventObserver { _, event ->
            session.onEvent(event)
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.hasMicPermission.value = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            session.pause()
        }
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
    onBack: (() -> Unit)? = null,
) {
    com.mesamanager.native_app.ui.reservation.ReservationConflictDialog(vm.reservationConflict)
    val modelState by ModelProvisioner.state.collectAsState()
    val hasPermission by vm.hasMicPermission.collectAsState()
    val currentMode by vm.mode.collectAsState()
    val mode = if (hasPermission) currentMode else VoiceMode.IDLE
    val partialText    by vm.partialText.collectAsState()
    val messages       by vm.messages.collectAsState()
    val aiStatus       by vm.aiProviderStatus.collectAsState()
    val startupNotice by vm.localStartup.notice.collectAsState()
    val listState      = rememberLazyListState()
    val scope          = rememberCoroutineScope()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) scope.launch { listState.animateScrollToItem(messages.size - 1) }
    }

    val providerLabel = when (aiStatus.name) {
        "LOCAL_LLAMA"    -> "IA local"
        "OLLAMA"         -> "Ollama"
        "FALLBACK_REGEX" -> "Básico"
        "UNAVAILABLE"    -> "Sin IA"
        else             -> if (mode == VoiceMode.IDLE) "En espera" else "Iniciando…"
    }
    val chipColor = providerColor[aiStatus.name] ?: Color(0xFF9CA3AF)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Asistente de voz", fontWeight = FontWeight.Bold, color = Color.White) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver", tint = Color.White)
                        }
                    }
                },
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
                            Icon(Icons.Default.Settings, contentDescription = "Ajustes del asistente", tint = Color.White)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
            )
        },
        containerColor = Stone50,
    ) { innerPadding ->
        if (modelState.isPreparing()) {
            AssistantPreparing(modelState, Modifier.fillMaxSize().padding(innerPadding))
            return@Scaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            (modelState as? ModelState.Unavailable)?.let { AssistantUnavailableBanner(it) }
            if (modelState is ModelState.Ready) {
                startupNotice?.let { message ->
                    Text(
                        message,
                        color = Color(0xFF92400E),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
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
                                Text(if (hasPermission) "Pulsa el micrófono para hablar" else "Micrófono desactivado", color = Stone500, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                Spacer(Modifier.height(4.dp))
                                Text(if (hasPermission) "Espera a que aparezca «Escuchando»" else "Pulsa el micrófono para dar permiso", color = Stone500, fontSize = 13.sp)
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

                if (hasPermission && partialText.isNotBlank()) {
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
                        VoiceMode.IDLE       -> if (hasPermission) "Pulsa para hablar" else "Sin permiso de micrófono"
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

// ── Model preparation (AND-006) ───────────────────────────────────────────────

private fun ModelState.isPreparing() =
    this is ModelState.Checking || this is ModelState.Preparing || this is ModelState.NeedsConfirmation

/** "Preparando el asistente… X%" while the asset pack / first-run copy is not finished. */
@Composable
fun AssistantPreparing(state: ModelState, modifier: Modifier = Modifier) {
    val confirmLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { ModelProvisioner.retry() }
    val percent = (state as? ModelState.Preparing)?.percent
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            if (percent != null) "Preparando el asistente… $percent%" else "Preparando el asistente…",
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            color = Green800,
        )
        Spacer(Modifier.height(16.dp))
        if (percent != null) {
            LinearProgressIndicator(
                progress = { percent / 100f },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                color = Green800,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                color = Green800,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            when (state) {
                is ModelState.Preparing -> state.detail
                is ModelState.NeedsConfirmation -> state.detail
                else -> "Comprobando el modelo de voz"
            },
            color = Stone500,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Solo ocurre una vez. Después el asistente funciona sin conexión.",
            color = Stone500,
            fontSize = 12.sp,
        )
        if (state is ModelState.NeedsConfirmation) {
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { ModelProvisioner.showConfirmation(confirmLauncher) },
                colors = ButtonDefaults.buttonColors(containerColor = Green800),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Continuar descarga") }
        }
    }
}

@Composable
private fun AssistantUnavailableBanner(state: ModelState.Unavailable) {
    Surface(color = Color(0xFFFEF3C7), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${state.reason} Mientras tanto funcionan los comandos básicos.",
                color = Color(0xFF92400E),
                fontSize = 12.sp,
                modifier = Modifier.weight(1f),
            )
            if (state.canRetry) {
                TextButton(onClick = { ModelProvisioner.retry() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Reintentar")
                }
            }
        }
    }
}
