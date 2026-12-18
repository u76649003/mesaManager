package com.mesamanager.native_app.ui.hablar

import android.app.Application
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mesamanager.native_app.ai.AIMessage
import com.mesamanager.native_app.ai.AIProvider
import com.mesamanager.native_app.ai.AIResponse
import com.mesamanager.native_app.ai.AISettings
import com.mesamanager.native_app.ai.DataQueryGuard
import com.mesamanager.native_app.ai.ConversationManager
import com.mesamanager.native_app.ai.LocalLlamaProvider
import com.mesamanager.native_app.ai.ModelProvisioner
import com.mesamanager.native_app.ai.ModelState
import com.mesamanager.native_app.ai.LocalPromptAdapter
import com.mesamanager.native_app.ai.NoAIProviderAvailableException
import com.mesamanager.native_app.ai.OllamaProvider
import com.mesamanager.native_app.ai.PendingAction
import com.mesamanager.native_app.ai.ToolDefinition
import com.mesamanager.native_app.ai.ToolExecutor
import com.mesamanager.native_app.ai.ToolRegistry
import com.mesamanager.native_app.ai.ToolResult
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationPayload
import com.mesamanager.native_app.data.repository.ReservationRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.plus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

private const val TAG = "HablarViewModel"

enum class VoiceMode { IDLE, LISTENING, PROCESSING, SPEAKING }

data class ChatMessage(val text: String, val isUser: Boolean)

/** Legacy: kept for compatibility with VoiceFab  */
data class PendingReservation(
    val name: String,
    val size: Int,
    val date: String,
    val time: String,
)

/** Indicates which AI provider is currently active */
enum class AIProviderStatus {
    UNKNOWN,
    LOCAL_LLAMA,     // On-device llama.cpp
    OLLAMA,          // Network Ollama
    FALLBACK_REGEX,  // No AI — using legacy regex NLP
    UNAVAILABLE,     // AI unavailable, regex working
}

/** Tool and legacy confirmations must expire together. */
internal class VoiceDialog {
    val conversation = ConversationManager()
    var pendingReservation: PendingReservation? = null

    fun clear() {
        conversation.endSession()
        pendingReservation = null
    }
}

class HablarViewModel(app: Application) : AndroidViewModel(app) {

    // ── Repositories ─────────────────────────────────────────────────────────
    private val floorRepo       = FloorRepository()
    private val reservationRepo = ReservationRepository()
    val reservationConflict = reservationRepo.conflict

    // ── AI layer ──────────────────────────────────────────────────────────────
    private val aiSettings      = AISettings(app.applicationContext)
    private val ollamaProvider  = OllamaProvider(aiSettings)
    private lateinit var localProvider: LocalLlamaProvider
    private val dialog = VoiceDialog()
    private val conversation get() = dialog.conversation
    private val toolExecutor    = ToolExecutor(floorRepo, reservationRepo)

    // ── Exposed state ─────────────────────────────────────────────────────────
    val hasMicPermission = MutableStateFlow(false)
    val mode             = MutableStateFlow(VoiceMode.IDLE)
    val partialText      = MutableStateFlow("")
    val messages         = MutableStateFlow<List<ChatMessage>>(emptyList())
    internal val localStartup = LocalModelStartup()
    val aiProviderStatus = MutableStateFlow(AIProviderStatus.UNKNOWN)

    private var tables: List<Table> = emptyList()
    private var tts: EngineThread<TextToSpeech>? = null
    @Volatile private var ttsReady = false
    private var work: VoiceWork? = null

    private val today    get() = Clock.System.todayIn(TimeZone.currentSystemDefault())
    private val todayStr get() = today.toString()

    // Spanish number words → digit (legacy NLP)
    private val numberWords = mapOf(
        "uno" to 1, "una" to 1, "dos" to 2, "tres" to 3, "cuatro" to 4,
        "cinco" to 5, "seis" to 6, "siete" to 7, "ocho" to 8, "nueve" to 9,
        "diez" to 10, "once" to 11, "doce" to 12, "trece" to 13,
        "catorce" to 14, "quince" to 15, "veinte" to 20,
    )

    // Days of week in Spanish (legacy NLP)
    private val dayNames = mapOf(
        "lunes" to kotlinx.datetime.DayOfWeek.MONDAY,
        "martes" to kotlinx.datetime.DayOfWeek.TUESDAY,
        "miércoles" to kotlinx.datetime.DayOfWeek.WEDNESDAY,
        "miercoles" to kotlinx.datetime.DayOfWeek.WEDNESDAY,
        "jueves" to kotlinx.datetime.DayOfWeek.THURSDAY,
        "viernes" to kotlinx.datetime.DayOfWeek.FRIDAY,
        "sábado" to kotlinx.datetime.DayOfWeek.SATURDAY,
        "sabado" to kotlinx.datetime.DayOfWeek.SATURDAY,
        "domingo" to kotlinx.datetime.DayOfWeek.SUNDAY,
    )

    init {
        viewModelScope.launch {
            try { tables = floorRepo.getAllTables() } catch (_: Exception) {}
        }
    }

    private fun startVoice() {
        val session = VoiceWork(viewModelScope.coroutineContext[Job], ::releaseVoice)
        work = session
        aiProviderStatus.value = AIProviderStatus.UNKNOWN
        localProvider = LocalLlamaProvider()
        val scope = viewModelScope + session.job
        // Every TextToSpeech call is a synchronous binder call into the engine.
        // Run them on the engine's own thread so a hung engine never blocks onPause.
        val speech = EngineThread<TextToSpeech>("tts")
        tts = speech
        speech.attach(TextToSpeech(getApplication<Application>()) { status ->
            if (status == TextToSpeech.SUCCESS) speech.post { engine ->
                engine.language = Locale("es", "ES")
                engine.setSpeechRate(0.9f)
                ttsReady = true
            }
        })
        scope.launch {
            ModelProvisioner.state
                .map { (it as? ModelState.Ready)?.file }
                .distinctUntilChanged()
                .collect {
                    aiProviderStatus.value = checked { detectProviderStatus() }
                }
        }
        // Session timeout watchdog
        scope.launch {
            while (true) {
                delay(15_000)
                if (conversation.isSessionTimedOut()) {
                    Log.i(TAG, "Session timed out — ending")
                    dialog.clear()
                }
            }
        }
    }

    // ── Public API ────────────────────────────────────────────────────────────

    fun stopVoice() {
        val session = work ?: return
        work = null
        session.stop()
    }

    private fun releaseVoice() {
        localStartup.reset()
        aiProviderStatus.value = AIProviderStatus.UNKNOWN
        localProvider.release()
        ollamaProvider.cancel()
        ttsReady = false
        val speech = tts
        tts = null
        speech?.close { engine ->
            engine.stop()
            engine.shutdown()
        }
        dialog.clear()
        partialText.value = ""
        mode.value = VoiceMode.IDLE
    }

    fun onStartListening() {
        if (work == null) startVoice()
        mode.value = VoiceMode.LISTENING
    }

    fun onPartialResult(text: String) { partialText.value = text }

    fun onRecognitionError() { partialText.value = ""; mode.value = VoiceMode.IDLE }

    /**
     * Entry point for every recognition result.
     * Routes to AI pipeline first; falls back to legacy regex NLP on failure.
     */
    fun onCommandReceived(raw: String) {
        val scope = viewModelScope + (work?.job ?: return)
        partialText.value = ""
        val text = raw.trim().lowercase()
        if (text.isBlank()) { mode.value = VoiceMode.IDLE; return }

        val command = stripWakeWord(text)
        messages.value = messages.value + ChatMessage(raw.trim(), isUser = true)
        mode.value = VoiceMode.PROCESSING

        // If only the wake word was spoken (command is empty after strip), start session and greet
        if (command.isBlank()) {
            scope.launch {
                if (!conversation.context.sessionActive) conversation.startSession()
                val greeting = "Dime."
                messages.value = messages.value + ChatMessage(greeting, isUser = false)
                mode.value = VoiceMode.SPEAKING
                speakAndWait(greeting)
                mode.value = VoiceMode.IDLE
            }
            return
        }

        scope.launch {
            val response = try {
                routeCommand(command)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                "No pude completar la operación."
            }
            currentCoroutineContext().ensureActive()
            messages.value = messages.value + ChatMessage(response, isUser = false)
            mode.value = VoiceMode.SPEAKING
            speakAndWait(response)
            mode.value = VoiceMode.IDLE
        }
    }

    fun getAISettings(): AISettings = aiSettings

    // ── Route command: AI first, regex fallback ───────────────────────────────

    // Some repository and provider adapters convert cancellation to error values.
    private suspend fun <T> checked(block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        val result = block()
        currentCoroutineContext().ensureActive()
        return result
    }

    private suspend fun routeCommand(command: String): String {
        // Session management
        if (!conversation.context.sessionActive) {
            conversation.startSession()
        } else {
            conversation.touchSession()
        }

        // End-of-session detection
        if (conversation.isSessionEndCommand(command)) {
            dialog.clear()
            return "Perfecto."
        }

        // If there's a pending confirmation, check yes/no BEFORE sending to AI
        // (more reliable than trusting AI with yes/no)
        conversation.context.pendingAction?.let { pending ->
            return handleConfirmationVoice(command, pending)
        }

        // A booking proposed by the rule-based NLP (e.g. via DataQueryGuard) is
        // confirmed there too, not by the model.
        if (dialog.pendingReservation != null) return checked { processWithLegacyNLP(command) }

        // Try AI pipeline
        return try {
            val provider = selectProvider()
            processWithAI(command, provider)
        } catch (e: NoAIProviderAvailableException) {
            Log.i(TAG, "No AI provider — using legacy regex NLP")
            currentCoroutineContext().ensureActive()
            aiProviderStatus.value = AIProviderStatus.FALLBACK_REGEX
            checked { processWithLegacyNLP(command) }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            aiProviderStatus.value = AIProviderStatus.FALLBACK_REGEX
            checked { processWithLegacyNLP(command) }
        }
    }

    // ── Provider selection ────────────────────────────────────────────────────

    private suspend fun selectProvider(): AIProvider {
        val pref = aiSettings.preferredProvider
        if (pref == "local" || pref == "auto") {
            if (startLocalModel()) {
                aiProviderStatus.value = AIProviderStatus.LOCAL_LLAMA
                return localProvider
            }
        }
        if (pref == "ollama" || pref == "auto") {
            if (checked { ollamaProvider.isAvailable() }) {
                aiProviderStatus.value = AIProviderStatus.OLLAMA
                return ollamaProvider
            }
        }
        throw NoAIProviderAvailableException()
    }

    private suspend fun startLocalModel(): Boolean = localStartup.start(
        fileReady = ModelProvisioner.state.value is ModelState.Ready,
        warmUp = localProvider::warmUp,
    )

    private suspend fun detectProviderStatus(): AIProviderStatus {
        val pref = aiSettings.preferredProvider
        if ((pref == "local" || pref == "auto") && startLocalModel()) return AIProviderStatus.LOCAL_LLAMA
        if ((pref == "ollama" || pref == "auto") && checked { ollamaProvider.isAvailable() }) {
            return AIProviderStatus.OLLAMA
        }
        return AIProviderStatus.UNAVAILABLE
    }

    // ── AI pipeline ───────────────────────────────────────────────────────────

    private suspend fun processWithAI(command: String, provider: AIProvider): String {
        conversation.addUserMessage(command)
        val request = conversation.buildRequest(tools = ToolRegistry.ALL)

        val response = provider.chat(request)
        currentCoroutineContext().ensureActive()
        if (response is AIResponse.Text && provider === localProvider && DataQueryGuard.isDataQuery(command)) {
            // Untrusted: the on-device model answered a data request without a tool.
            Log.i(TAG, "Local model answered a data request without tools — using rule-based NLP")
            val answer = checked { processWithLegacyNLP(command) }
            conversation.addAssistantMessage(answer)
            return answer
        }
        return when (response) {
            is AIResponse.Text -> {
                conversation.addAssistantMessage(response.content)
                response.content
            }
            is AIResponse.ToolCall -> {
                val toolCall = response.call
                conversation.addAssistantToolCall(toolCall.id, toolCall.name, LocalPromptAdapter.argsToJson(toolCall.arguments))

                when (val result = checked { toolExecutor.execute(toolCall, conversation.context) }) {
                    is ToolResult.Success -> {
                        conversation.addToolResult(toolCall.name, toolCall.id, result.result)
                        // Update context with results
                        updateContextFromToolResult(toolCall.name, result.result)
                        // Ask AI to formulate the natural language response. Tools stay in the
                        // request so the local engine reuses its cached prompt prefix; if the
                        // model chains another tool call we speak the tool result instead.
                        val followUp = conversation.buildRequest(tools = ToolRegistry.ALL)
                        when (val finalResponse = checked { provider.chat(followUp) }) {
                            is AIResponse.Text -> {
                                conversation.addAssistantMessage(finalResponse.content)
                                finalResponse.content
                            }
                            else -> {
                                // Speak the tool result itself rather than a meaningless "Listo."
                                val fallback = result.result
                                    .replace(Regex("""\s*\[id=[a-f0-9\-]{36}]"""), "")
                                    .trim().take(300).ifBlank { "Listo." }
                                conversation.addAssistantMessage(fallback)
                                fallback
                            }
                        }
                    }
                    is ToolResult.NeedsConfirmation -> {
                        conversation.updateContext { withPendingAction(result.action) }
                        conversation.addAssistantMessage(result.confirmationQuestion)
                        result.confirmationQuestion
                    }
                    is ToolResult.Failure -> {
                        val msg = "No pude completar la operación: ${result.message}"
                        conversation.addToolResult(toolCall.name, toolCall.id, "ERROR: ${result.message}")
                        conversation.addAssistantMessage(msg)
                        msg
                    }
                    is ToolResult.UnknownTool -> {
                        val msg = "No reconozco esa operación."
                        conversation.addAssistantMessage(msg)
                        msg
                    }
                }
            }
            is AIResponse.Error -> {
                throw Exception(response.message, response.cause)
            }
        }
    }

    // ── Confirmation handler ──────────────────────────────────────────────────

    private suspend fun handleConfirmationVoice(command: String, pending: PendingAction): String {
        val isYes = isConfirmation(command)
        val isNo  = isDenial(command)
        return when {
            isYes -> {
                conversation.updateContext { clearPending() }
                when (val result = checked { toolExecutor.executePendingAction(pending) }) {
                    is ToolResult.Success -> {
                        val msg = "Hecho."
                        conversation.addUserMessage(command)
                        conversation.addAssistantMessage(msg)
                        msg
                    }
                    is ToolResult.Failure -> {
                        val msg = "No pude hacerlo: ${result.message}"
                        conversation.addAssistantMessage(msg)
                        msg
                    }
                    else -> { conversation.updateContext { clearPending() }; "De acuerdo." }
                }
            }
            isNo -> {
                conversation.updateContext { clearPending() }
                val msg = "De acuerdo, cancelado."
                conversation.addAssistantMessage(msg)
                msg
            }
            else -> "Di «sí» para confirmar o «no» para cancelar. ${pending.description}"
        }
    }

    private fun isConfirmation(text: String) =
        listOf("sí", "si", "confirma", "correcto", "adelante", "ok", "vale", "venga", "perfecto", "afirmativo", "claro")
            .any { text.contains(it) }

    private fun isDenial(text: String) =
        listOf("no", "cancela", "cancelo", "mejor no", "equivocado", "error")
            .any { text.contains(it) }

    // ── Context updates after tool execution ──────────────────────────────────

    private fun updateContextFromToolResult(toolName: String, result: String) {
        // Parse ID references from result strings like "[id=UUID]"
        val idRe = Regex("""\[id=([a-f0-9\-]{36})\]""")
        val foundId = idRe.find(result)?.groupValues?.get(1)
        when (toolName) {
            "buscar_mejor_mesa", "consultar_mesas_libres" -> {
                if (foundId != null) conversation.updateContext { copy(activeTableId = foundId) }
            }
            "buscar_reserva", "consultar_reservas" -> {
                if (foundId != null) conversation.updateContext { copy(activeReservationId = foundId) }
            }
        }
    }

    // ── TTS with proper callback ──────────────────────────────────────────────

    private suspend fun speakAndWait(text: String) {
        if (!ttsReady || tts == null) {
            // Fallback: estimate timing if TTS not ready
            delay(text.length * 55L + 1000L)
            return
        }
        suspendCancellableCoroutine<Unit> { cont ->
            val utteranceId = java.util.UUID.randomUUID().toString()
            val speech = tts!!
            val completed = java.util.concurrent.atomic.AtomicBoolean()
            fun finish(id: String?) {
                if (id == utteranceId && completed.compareAndSet(false, true)) cont.resume(Unit)
            }
            val posted = speech.post { engine ->
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) = finish(id)
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) = finish(id)
                    override fun onError(id: String?, errorCode: Int) = finish(id)
                })
                if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId) == TextToSpeech.ERROR) {
                    finish(utteranceId)
                }
            }
            if (!posted) finish(utteranceId)
        }
    }

    // ── Wake word stripping ───────────────────────────────────────────────────

    /**
     * Strips wake word prefixes: "ey mesa", "oye mesa", "hey mesa", or bare "mesa" at start.
     * Returns blank string if only the wake word was spoken.
     */
    private fun stripWakeWord(text: String): String {
        // "ey/oye/hey <word> [rest]" — strip the activation phrase
        val wakeRe = Regex("^(ey|oye|hey)\\s+\\S+\\s*")
        val afterWake = wakeRe.replace(text, "").trim()
        if (afterWake != text) return afterWake   // wake word was present and stripped

        // Also handle bare "mesa [,] [rest]" at the very start
        val mesaRe = Regex("^mesa[,\\s]+")
        val afterMesa = mesaRe.replace(text, "").trim()
        if (afterMesa != text) return afterMesa

        return text  // no wake word found — pass through as-is (session already active)
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // LEGACY REGEX NLP — used as fallback when no AI provider is available
    // This is the original processNLP from the first implementation.
    // DO NOT remove — it keeps the app functional without AI.
    // ═══════════════════════════════════════════════════════════════════════════

    private suspend fun processWithLegacyNLP(cmd: String): String {
        // Check legacy pending reservation confirmation first
        dialog.pendingReservation?.let { pending ->
            return handleLegacyConfirmation(cmd, pending)
        }

        return when {
            isAbout(cmd, "mesas libres", "mesas disponibles", "cuántas libres", "hay libres") ||
            (contains(cmd, "libre") && contains(cmd, "mesa")) -> {
                val av = tables.count { it.status == "available" }
                val oc = tables.count { it.status == "occupied" }
                val re = tables.count { it.status == "reserved" }
                "Hay $av mesas libres, $oc ocupadas y $re reservadas"
            }
            isAbout(cmd, "mesas ocupadas", "cuántas ocupadas") ||
            (contains(cmd, "ocupad") && contains(cmd, "mesa")) ->
                "Ahora mismo hay ${tables.count { it.status == "occupied" }} mesas ocupadas"
            isAbout(cmd, "cuántas mesas", "mesas hay", "total mesas") ->
                "Total ${tables.size} mesas. ${tables.count { it.status == "available" }} libres ahora"
            (contains(cmd, "reserva") && (contains(cmd, "hoy") || contains(cmd, "cuántas") || contains(cmd, "hay"))) &&
            !isCreationIntent(cmd) -> {
                try {
                    val list = reservationRepo.getReservationsByDate(todayStr)
                    "Tienes ${list.size} reservas para hoy"
                } catch (_: Exception) { "No pude consultar las reservas" }
            }
            contains(cmd, "reserva") && contains(cmd, "mañana") && !isCreationIntent(cmd) -> {
                try {
                    val list = reservationRepo.getReservationsByDate(today.plus(1, DateTimeUnit.DAY).toString())
                    "Mañana hay ${list.size} reservas"
                } catch (_: Exception) { "No pude consultar las reservas de mañana" }
            }
            isCreationIntent(cmd) -> handleLegacyReservationCreation(cmd)
            isAbout(cmd, "estado", "resumen", "cómo está", "cómo va", "qué tal", "situación") -> {
                val av = tables.count { it.status == "available" }
                val oc = tables.count { it.status == "occupied" }
                try {
                    val re = reservationRepo.getReservationsByDate(todayStr).size
                    "Ahora: $oc mesas ocupadas, $av libres, $re reservas hoy"
                } catch (_: Exception) { "$oc mesas ocupadas, $av libres" }
            }
            isAbout(cmd, "ayuda", "qué puedes", "qué sabes", "comandos") ->
                "Puedo decirte mesas libres, reservas de hoy, resumen del servicio, o crear una reserva"
            else ->
                "No entendí bien. Dime por ejemplo: mesas libres, reservas de hoy, o reserva para Pedro 4 personas a las 21"
        }
    }

    private fun isCreationIntent(cmd: String) =
        (contains(cmd, "reserva") || contains(cmd, "crea") || contains(cmd, "apunta") || contains(cmd, "anota")) &&
        (contains(cmd, "persona") || contains(cmd, "para ") || extractNumber(cmd) != null)

    private fun handleLegacyReservationCreation(cmd: String): String {
        val name = extractName(cmd) ?: return "No entendí el nombre. Di: reserva para Juan, 4 personas a las 21"
        val size = extractNumber(cmd) ?: return "No entendí cuántas personas. ¿Para cuántas?"
        val time = extractTime(cmd) ?: return "No entendí la hora. ¿A qué hora?"
        val date = extractDate(cmd) ?: todayStr
        val displayDate = if (date == todayStr) "hoy" else formatDateSpanish(date)
        dialog.pendingReservation = PendingReservation(name, size, date, time)
        return "¿Confirmo reserva para $name, $size ${if (size == 1) "persona" else "personas"} $displayDate a las $time?"
    }

    private suspend fun handleLegacyConfirmation(cmd: String, pending: PendingReservation): String {
        val isYes = isConfirmation(cmd)
        val isNo  = isDenial(cmd)
        return when {
            isYes -> {
                dialog.pendingReservation = null
                try {
                    reservationRepo.createReservation(ReservationPayload(
                        guest_name = pending.name,
                        party_size = pending.size,
                        date = pending.date,
                        time = pending.time,
                    ), voice = true)
                    "Hecho. Reserva para ${pending.name}, ${pending.size} personas a las ${pending.time} guardada"
                } catch (e: Exception) {
                    "No pude guardar la reserva"
                }
            }
            isNo -> { dialog.pendingReservation = null; "De acuerdo, reserva cancelada" }
            else -> "Di «sí» para confirmar o «no» para cancelar la reserva de ${pending.name}"
        }
    }

    // ── Legacy extraction helpers ─────────────────────────────────────────────

    private fun extractName(text: String): String? {
        val nameRe = Regex("""para\s+([A-Za-záéíóúàèìòùäëïöüÁÉÍÓÚÑñ][A-Za-záéíóúàèìòùäëïöüÁÉÍÓÚÑñ\-']{1,}(?:\s+[A-Za-záéíóúàèìòùäëïöüÁÉÍÓÚÑñ][A-Za-záéíóúàèìòùäëïöüÁÉÍÓÚÑñ\-']{1,}){0,2})""")
        val skipWords = setOf("hoy", "mañana", "pasado", "próximo", "proximo", "esta", "el", "la", "las", "los") +
                        numberWords.keys + (1..30).map { it.toString() }.toSet()
        for (m in nameRe.findAll(text)) {
            val candidate = m.groupValues[1].trim()
            val firstWord = candidate.split(" ").first().lowercase()
            if (firstWord !in skipWords && !firstWord.all { it.isDigit() }) {
                return candidate.split(" ").take(2).joinToString(" ").replaceFirstChar { it.uppercase() }
            }
        }
        return null
    }

    private fun extractNumber(text: String): Int? {
        val digitRe = Regex("""(\d+)\s*person""")
        digitRe.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        val words = text.split(Regex("\\s+"))
        for (i in words.indices) {
            if (words[i].startsWith("person") && i > 0) {
                val n = words[i - 1].toIntOrNull() ?: numberWords[words[i - 1].lowercase()]
                if (n != null) return n
            }
        }
        for ((word, num) in numberWords) if (text.contains(word)) return num
        return null
    }

    private fun extractTime(text: String): String? {
        val timeRe1 = Regex("""a\s+las?\s+(\d{1,2})(?:[:\s](\d{2}))?""")
        timeRe1.find(text)?.let { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].takeIf { it.isNotEmpty() } ?: "00"
            return "${h.toString().padStart(2, '0')}:$min"
        }
        val nightRe = Regex("""(\d{1,2})\s+de\s+la\s+(noche|tarde|madrugada|mañana)""")
        nightRe.find(text)?.let { m ->
            var h = m.groupValues[1].toInt()
            val period = m.groupValues[2]
            if (period in listOf("noche", "tarde") && h < 12) h += 12
            return "${h.toString().padStart(2, '0')}:00"
        }
        for ((word, num) in numberWords) {
            if (text.contains(word)) {
                val after = text.substringAfter(word)
                if (after.contains("noche") || after.contains("tarde")) {
                    val h = if (num < 12) num + 12 else num
                    return "${h.toString().padStart(2, '0')}:00"
                }
                if (text.contains("las $word") || text.contains("la $word")) {
                    return "${num.toString().padStart(2, '0')}:00"
                }
            }
        }
        val bareRe = Regex("""(?<!\d)(\d{1,2}):(\d{2})(?!\d)""")
        bareRe.find(text)?.let { m ->
            val h = m.groupValues[1].toInt()
            return "${h.toString().padStart(2, '0')}:${m.groupValues[2]}"
        }
        return null
    }

    private fun extractDate(text: String): String? {
        val base = today
        if (contains(text, "hoy")) return todayStr
        if (contains(text, "mañana") && !contains(text, "pasado")) return base.plus(1, DateTimeUnit.DAY).toString()
        if (contains(text, "pasado mañana")) return base.plus(2, DateTimeUnit.DAY).toString()
        for ((dayName, dow) in dayNames) {
            if (text.contains(dayName)) {
                val current = base.dayOfWeek
                var diff = dow.ordinal - current.ordinal
                if (diff <= 0) diff += 7
                return base.plus(diff, DateTimeUnit.DAY).toString()
            }
        }
        val monthNames = mapOf(
            "enero" to 1, "febrero" to 2, "marzo" to 3, "abril" to 4,
            "mayo" to 5, "junio" to 6, "julio" to 7, "agosto" to 8,
            "septiembre" to 9, "octubre" to 10, "noviembre" to 11, "diciembre" to 12,
        )
        val dateTextRe = Regex("""(\d{1,2})\s+de\s+(${monthNames.keys.joinToString("|")})""")
        dateTextRe.find(text)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = monthNames[m.groupValues[2]] ?: return@let
            val year = if (month < base.monthNumber || (month == base.monthNumber && day < base.dayOfMonth)) base.year + 1 else base.year
            return try { kotlinx.datetime.LocalDate(year, month, day).toString() } catch (_: Exception) { null }
        }
        val dateSlashRe = Regex("""(\d{1,2})/(\d{1,2})""")
        dateSlashRe.find(text)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = m.groupValues[2].toInt()
            val year = if (month < base.monthNumber) base.year + 1 else base.year
            return try { kotlinx.datetime.LocalDate(year, month, day).toString() } catch (_: Exception) { null }
        }
        return null
    }

    private fun isAbout(text: String, vararg keywords: String) = keywords.any { text.contains(it) }
    private fun contains(text: String, kw: String) = text.contains(kw)

    private fun formatDateSpanish(date: String): String {
        return try {
            val d = kotlinx.datetime.LocalDate.parse(date)
            val months = listOf("", "enero", "febrero", "marzo", "abril", "mayo", "junio",
                "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")
            "el ${d.dayOfMonth} de ${months[d.monthNumber]}"
        } catch (_: Exception) { date }
    }

    override fun onCleared() {
        stopVoice()
        super.onCleared()
    }
}
