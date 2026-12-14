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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mesamanager.native_app.ui.theme.Green800
import com.mesamanager.native_app.ui.theme.Stone50
import com.mesamanager.native_app.ui.theme.Stone500
import java.util.Locale

enum class VoiceState { IDLE, LISTENING, PROCESSING, RESULT, ERROR }

@Composable
fun HablarScreen() {
    val context = LocalContext.current
    var voiceState by remember { mutableStateOf(VoiceState.IDLE) }
    var transcript by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf("") }
    var hasPermission by remember { mutableStateOf(false) }

    val speechRecognizer = remember { SpeechRecognizer.createSpeechRecognizer(context) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        if (!granted) errorMsg = "Permiso de micrófono denegado"
    }

    // Check permission on first composition
    LaunchedEffect(Unit) {
        val pm = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
        hasPermission = (pm == android.content.pm.PackageManager.PERMISSION_GRANTED)
    }

    // Pulse animation when listening
    val pulse = rememberInfiniteTransition(label = "pulse")
    val pulseScale by pulse.animateFloat(
        initialValue = 1f,
        targetValue = if (voiceState == VoiceState.LISTENING) 1.18f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(700, easing = EaseInOut),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "micScale",
    )

    DisposableEffect(Unit) {
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { voiceState = VoiceState.LISTENING }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { voiceState = VoiceState.PROCESSING }
            override fun onError(error: Int) {
                val msg = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "Error de audio"
                    SpeechRecognizer.ERROR_NO_MATCH -> "No entendí, intenta de nuevo"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Sin voz detectada"
                    SpeechRecognizer.ERROR_NETWORK -> "Sin conexión a red"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Permiso de micro requerido"
                    else -> "Error ($error), intenta de nuevo"
                }
                errorMsg = msg
                voiceState = VoiceState.ERROR
            }
            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                transcript = matches?.firstOrNull() ?: ""
                voiceState = VoiceState.RESULT
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!partial.isNullOrEmpty()) transcript = partial[0]
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        onDispose { speechRecognizer.destroy() }
    }

    fun startListening() {
        transcript = ""
        errorMsg = ""
        voiceState = VoiceState.IDLE
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale("es", "ES").toString())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        speechRecognizer.startListening(intent)
    }

    fun stopListening() {
        speechRecognizer.stopListening()
        voiceState = VoiceState.PROCESSING
    }

    Scaffold(
        topBar = {
            @OptIn(ExperimentalMaterial3Api::class)
            TopAppBar(
                title = { Text("Asistente de voz", fontWeight = FontWeight.Bold, color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
            )
        },
        containerColor = Stone50,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(32.dp))

            // Status label
            Text(
                text = when (voiceState) {
                    VoiceState.IDLE -> if (hasPermission) "Pulsa para hablar" else "Permiso de micrófono requerido"
                    VoiceState.LISTENING -> "Escuchando…"
                    VoiceState.PROCESSING -> "Procesando…"
                    VoiceState.RESULT -> "Escuchado:"
                    VoiceState.ERROR -> errorMsg
                },
                fontSize = 16.sp,
                color = when (voiceState) {
                    VoiceState.ERROR -> Color(0xFFDC2626)
                    VoiceState.LISTENING -> Green800
                    else -> Stone500
                },
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(32.dp))

            // Mic button
            Box(
                modifier = Modifier
                    .scale(if (voiceState == VoiceState.LISTENING) pulseScale else 1f)
                    .size(96.dp)
                    .clip(CircleShape)
                    .background(
                        when (voiceState) {
                            VoiceState.LISTENING -> Green800
                            VoiceState.PROCESSING -> Color(0xFF4B5563)
                            VoiceState.ERROR -> Color(0xFFDC2626)
                            else -> if (hasPermission) Green800 else Color(0xFF9CA3AF)
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                IconButton(
                    onClick = {
                        when {
                            !hasPermission -> permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            voiceState == VoiceState.LISTENING -> stopListening()
                            voiceState != VoiceState.PROCESSING -> startListening()
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Icon(
                        imageVector = when {
                            !hasPermission -> Icons.Default.MicOff
                            voiceState == VoiceState.LISTENING -> Icons.Default.Stop
                            else -> Icons.Default.Mic
                        },
                        contentDescription = "Micrófono",
                        tint = Color.White,
                        modifier = Modifier.size(44.dp),
                    )
                }
            }

            // Ring when listening
            if (voiceState == VoiceState.LISTENING) {
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .scale(pulseScale * 1.3f)
                        .size(96.dp)
                        .clip(CircleShape)
                        .border(2.dp, Green800.copy(alpha = 0.3f), CircleShape),
                )
            }

            Spacer(Modifier.height(40.dp))

            // Loading indicator while processing
            if (voiceState == VoiceState.PROCESSING) {
                CircularProgressIndicator(color = Green800)
                Spacer(Modifier.height(16.dp))
            }

            // Transcript card
            if (transcript.isNotBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    elevation = CardDefaults.cardElevation(2.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Has dicho:",
                            fontSize = 12.sp,
                            color = Stone500,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            transcript,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF1C1917),
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                // Action hint
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF0FDF4)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Próximas funciones de voz:",
                            fontSize = 12.sp,
                            color = Green800,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("• \"Reserva para 4 personas a las 21:00\"", fontSize = 13.sp)
                        Text("• \"¿Cuántas mesas libres hay?\"", fontSize = 13.sp)
                        Text("• \"Cancela la reserva de García\"", fontSize = 13.sp)
                    }
                }
            }

            // Reset button after result/error
            if (voiceState in listOf(VoiceState.RESULT, VoiceState.ERROR)) {
                Spacer(Modifier.height(24.dp))
                OutlinedButton(
                    onClick = { voiceState = VoiceState.IDLE; transcript = "" },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Green800),
                ) {
                    Text("Volver a intentar")
                }
            }
        }
    }
}
