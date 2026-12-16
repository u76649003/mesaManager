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
import com.mesamanager.native_app.data.SupabaseClient
import io.github.jan.supabase.auth.auth
import com.mesamanager.native_app.ai.ConversationManager
import com.mesamanager.native_app.ai.GeminiProvider
import com.mesamanager.native_app.ai.LocalLlamaProvider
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

// ── AND-005: multi-turn reservation collection ────────────────────────────────

data class ReservationDraft(
    val name: String? = null,
    val date: String? = null,       // ISO "2026-12-20" or "hoy"/"mañana" (resolved to ISO)
    val time: String? = null,       // "22:00"
    val guests: Int? = null,
    val tableNumbers: List<Int> = emptyList(),
    val notes: String? = null,
)

enum class CollectionField { NAME, DATE, TIME, GUESTS, TABLES, CONFIRM }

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
    GEMINI,          // Google Gemini API
    OLLAMA,          // Network Ollama
    NLP_LOCAL,       // Built-in NLP — primary mode when no AI configured
    FALLBACK_REGEX,  // Built-in NLP — AI pipeline failed, fell back
    UNAVAILABLE,     // AI unavailable (transient init state)
}

class HablarViewModel(app: Application) : AndroidViewModel(app) {

    // ── Repositories ─────────────────────────────────────────────────────────
    private val floorRepo       = FloorRepository()
    private val reservationRepo = ReservationRepository()

    // ── AI layer ──────────────────────────────────────────────────────────────
    private val aiSettings      = AISettings(
        app.applicationContext,
        userId = SupabaseClient.client.auth.currentUserOrNull()?.id,
    )
    private val geminiProvider  = GeminiProvider(aiSettings)
    private val ollamaProvider  = OllamaProvider(aiSettings)
    private val localProvider   = LocalLlamaProvider(app.applicationContext, aiSettings)

    // Pending NLP operations waiting confirmation
    private var pendingCancellation: com.mesamanager.native_app.data.model.Reservation? = null
    private var reservationDraft: ReservationDraft? = null
    private var sessionGreeted = false
    private val conversation    = ConversationManager()
    private val toolExecutor    = ToolExecutor(floorRepo, reservationRepo)

    // ── Exposed state ─────────────────────────────────────────────────────────
    val mode             = MutableStateFlow(VoiceMode.IDLE)
    val partialText      = MutableStateFlow("")
    val messages         = MutableStateFlow<List<ChatMessage>>(emptyList())
    val aiProviderStatus = MutableStateFlow(AIProviderStatus.UNKNOWN)

    private var tables: List<Table> = emptyList()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var sessionJob: Job? = null
    private var listeningTimeout: Job? = null

    // Legacy pending reservation — used as fallback when AI is unavailable
    private var pendingReservation: PendingReservation? = null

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
        tts = TextToSpeech(app.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("es", "ES")
                tts?.setSpeechRate(0.9f)
                tts?.setPitch(1.0f)
                ttsReady = true
            }
        }
        viewModelScope.launch {
            try { tables = floorRepo.getAllTables() } catch (_: Exception) {}
        }
        // Probe AI availability at startup
        viewModelScope.launch {
            aiProviderStatus.value = detectProviderStatus()
        }
        // Session timeout watchdog
        viewModelScope.launch {
            while (true) {
                delay(15_000)
                if (conversation.isSessionTimedOut()) {
                    Log.i(TAG, "Session timed out — ending")
                    conversation.endSession()
                }
            }
        }
    }

    // ── Public API ────────────────────────────────────────────────────────────

    fun onStartListening() {
        mode.value = VoiceMode.LISTENING
        listeningTimeout?.cancel()
        listeningTimeout = viewModelScope.launch {
            delay(10_000L)
            if (mode.value == VoiceMode.LISTENING) {
                mode.value = VoiceMode.IDLE
                partialText.value = ""
            }
        }
    }

    fun onPartialResult(text: String) { partialText.value = text }

    fun onRecognitionError() {
        listeningTimeout?.cancel()
        partialText.value = ""
        mode.value = VoiceMode.IDLE
    }

    /**
     * Entry point for every recognition result.
     * Routes to AI pipeline first; falls back to legacy regex NLP on failure.
     */
    fun onCommandReceived(raw: String) {
        listeningTimeout?.cancel()
        partialText.value = ""
        val text = raw.trim().lowercase()
        if (text.isBlank()) { mode.value = VoiceMode.IDLE; return }

        val command = stripWakeWord(text)
        messages.value = messages.value + ChatMessage(raw.trim(), isUser = true)
        mode.value = VoiceMode.PROCESSING

        // If only the wake word was spoken (command is empty after strip), start session and greet
        if (command.isBlank()) {
            viewModelScope.launch {
                if (!conversation.context.sessionActive) conversation.startSession()
                val greeting = if (!sessionGreeted) {
                    sessionGreeted = true
                    "Buenas, ¿qué necesitas?"
                } else "Dime."
                messages.value = messages.value + ChatMessage(greeting, isUser = false)
                mode.value = VoiceMode.SPEAKING
                try { speakAndWait(greeting) } catch (_: Exception) {}
                mode.value = VoiceMode.IDLE
            }
            return
        }

        viewModelScope.launch {
            val response = try {
                routeCommand(command)
            } catch (e: Exception) {
                Log.e(TAG, "routeCommand failed", e)
                "Ha habido un error. Inténtalo de nuevo."
            }
            messages.value = messages.value + ChatMessage(response, isUser = false)
            mode.value = VoiceMode.SPEAKING
            try { speakAndWait(response) } catch (_: Exception) {}
            mode.value = VoiceMode.IDLE
        }
    }

    fun getAISettings(): AISettings = aiSettings

    // ── Route command: AI first, regex fallback ───────────────────────────────

    private suspend fun routeCommand(command: String): String {
        // Session management
        if (!conversation.context.sessionActive) {
            conversation.startSession()
        } else {
            conversation.touchSession()
        }

        // End-of-session detection
        if (conversation.isSessionEndCommand(command)) {
            conversation.endSession()
            sessionGreeted = false
            reservationDraft = null
            return "Perfecto."
        }

        // If there's a pending confirmation, check yes/no BEFORE sending to AI
        // (more reliable than trusting AI with yes/no)
        conversation.context.pendingAction?.let { pending ->
            return handleConfirmationVoice(command, pending)
        }

        // Skip AI pipeline entirely when no provider is configured — NLP is primary
        if (!hasAIProvider()) {
            aiProviderStatus.value = AIProviderStatus.NLP_LOCAL
            return processWithLocalNLP(command)
        }

        // Try AI pipeline; fall back to NLP on any failure
        return try {
            val provider = selectProvider()
            processWithAI(command, provider)
        } catch (e: NoAIProviderAvailableException) {
            Log.i(TAG, "No AI provider available — using local NLP")
            aiProviderStatus.value = AIProviderStatus.NLP_LOCAL
            processWithLocalNLP(command)
        } catch (e: Exception) {
            Log.w(TAG, "AI pipeline error — falling back to local NLP: ${e.message}")
            aiProviderStatus.value = AIProviderStatus.FALLBACK_REGEX
            processWithLocalNLP(command)
        }
    }

    // ── Provider selection ────────────────────────────────────────────────────

    /** True if any cloud/local AI provider might work — no network calls. */
    private fun hasAIProvider(): Boolean =
        aiSettings.localModelEnabled ||
        aiSettings.geminiEnabled ||
        aiSettings.ollamaEnabled

    private suspend fun selectProvider(): AIProvider {
        val pref = aiSettings.preferredProvider
        if (pref == "local" || pref == "auto") {
            if (localProvider.isAvailable()) {
                aiProviderStatus.value = AIProviderStatus.LOCAL_LLAMA
                return localProvider
            }
        }
        // Gemini: works on any network, no external server needed
        if (geminiProvider.isAvailable()) {
            aiProviderStatus.value = AIProviderStatus.GEMINI
            return geminiProvider
        }
        if (pref == "ollama" || pref == "auto") {
            if (ollamaProvider.isAvailable()) {
                aiProviderStatus.value = AIProviderStatus.OLLAMA
                return ollamaProvider
            }
        }
        throw NoAIProviderAvailableException()
    }

    private suspend fun detectProviderStatus(): AIProviderStatus {
        if (localProvider.isAvailable()) return AIProviderStatus.LOCAL_LLAMA
        if (geminiProvider.isAvailable()) return AIProviderStatus.GEMINI
        if (ollamaProvider.isAvailable()) return AIProviderStatus.OLLAMA
        return AIProviderStatus.NLP_LOCAL
    }

    // ── AI pipeline ───────────────────────────────────────────────────────────

    private suspend fun processWithAI(command: String, provider: AIProvider): String {
        conversation.addUserMessage(command)
        val request = conversation.buildRequest(tools = ToolRegistry.ALL)

        return when (val response = provider.chat(request)) {
            is AIResponse.Text -> {
                conversation.addAssistantMessage(response.content)
                response.content
            }
            is AIResponse.ToolCall -> {
                val toolCall = response.call
                Log.i(TAG, "AI tool call: ${toolCall.name}(${toolCall.arguments})")
                conversation.addAssistantToolCall(toolCall.id, toolCall.name, toolCall.arguments.toString())

                when (val result = toolExecutor.execute(toolCall, conversation.context)) {
                    is ToolResult.Success -> {
                        conversation.addToolResult(toolCall.name, toolCall.id, result.result)
                        // Update context with results
                        updateContextFromToolResult(toolCall.name, result.result)
                        // Ask AI to formulate the natural language response
                        val followUp = conversation.buildRequest(tools = ToolRegistry.ALL)
                        when (val finalResponse = provider.chat(followUp)) {
                            is AIResponse.Text -> {
                                conversation.addAssistantMessage(finalResponse.content)
                                finalResponse.content
                            }
                            else -> {
                                val fallback = "Listo."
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
                Log.w(TAG, "AI error: ${response.message}")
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
                when (val result = toolExecutor.executePendingAction(pending)) {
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
        val timeout = (text.length * 100L + 3000L).coerceAtMost(30_000L)
        kotlinx.coroutines.withTimeoutOrNull(timeout) {
            suspendCancellableCoroutine<Unit> { cont ->
                val utteranceId = "utt_${System.currentTimeMillis()}"
                tts!!.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { if (cont.isActive) cont.resume(Unit) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { if (cont.isActive) cont.resume(Unit) }
                    override fun onError(utteranceId: String?, errorCode: Int) { if (cont.isActive) cont.resume(Unit) }
                })
                tts!!.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                cont.invokeOnCancellation { tts?.stop() }
            }
        }
        // Si timeout, seguimos — el TTS puede estar reproduciendo pero no bloqueamos
    }

    // ── Wake word stripping ───────────────────────────────────────────────────

    /**
     * Strips wake word prefixes: "ey [name]", "oye [name]", "hey [name]", or bare "[name]" at start.
     * Returns blank string if only the wake word was spoken.
     * The assistant name is read from AISettings (default "Mesa"), so it's user-configurable.
     */
    private fun stripWakeWord(text: String): String {
        // "ey/oye/hey <word> [rest]" — strip the activation phrase (works for any name)
        val wakeRe = Regex("^(ey|oye|hey)\\s+\\S+\\s*")
        val afterWake = wakeRe.replace(text, "").trim()
        if (afterWake != text) return afterWake

        // Bare "[assistantName] [,] [rest]" at the very start
        val name = aiSettings.assistantName.lowercase()
        val nameRe = Regex("^${Regex.escape(name)}[,\\s]+", RegexOption.IGNORE_CASE)
        val afterName = nameRe.replace(text, "").trim()
        if (afterName != text) return afterName

        return text  // no wake word found — pass through as-is (session already active)
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // LOCAL NLP — primary mode when no AI provider is configured.
    // Also used as fallback when the AI pipeline fails.
    // Secretary-tone responses: short, direct, professional.
    // ═══════════════════════════════════════════════════════════════════════════

    private suspend fun processWithLocalNLP(cmd: String): String {
        // 1. Active multi-turn reservation collection
        reservationDraft?.let { draft ->
            return handleReservationCollection(cmd, draft)
        }
        // 2. Pending NLP cancellation confirmation
        pendingCancellation?.let { res ->
            return handleNlpCancellationConfirmation(cmd, res)
        }
        // 3. Pending legacy reservation confirmation
        pendingReservation?.let { pending ->
            return handleLegacyConfirmation(cmd, pending)
        }

        return when {
            // ── CANCEL by name ──────────────────────────────────────────────
            (contains(cmd, "cancela") || contains(cmd, "cancele") || contains(cmd, "anula")) &&
            contains(cmd, "reserva") ->
                handleNlpCancelByName(cmd)

            // ── SEARCH by name ──────────────────────────────────────────────
            (contains(cmd, "busca") || contains(cmd, "busco") || contains(cmd, "buscar")) &&
            contains(cmd, "reserva") ->
                handleNlpSearchByName(cmd)

            // ── NEXT ARRIVAL ────────────────────────────────────────────────
            contains(cmd, "siguiente") ||
            (contains(cmd, "próxima") || contains(cmd, "proxima")) ||
            ((contains(cmd, "cuándo") || contains(cmd, "cuando") ||
              contains(cmd, "qué hora") || contains(cmd, "que hora")) && contains(cmd, "llega")) ->
                handleNlpNextArrival()

            // ── COMENSALES / TOTAL PERSONS ──────────────────────────────────
            (contains(cmd, "persona") || contains(cmd, "comensal") || contains(cmd, "cubierto")) &&
            (contains(cmd, "cuánta") || contains(cmd, "cuanta") ||
             contains(cmd, "cuántos") || contains(cmd, "cuantos") || contains(cmd, "total")) ->
                handleNlpComensalesCount()

            // ── TABLE CAPACITY search ───────────────────────────────────────
            (contains(cmd, "sitio para") || contains(cmd, "mesa para") || contains(cmd, "hay para")) &&
            extractNumber(cmd) != null ->
                handleNlpTableByCapacity(cmd)

            // ── PENDING CONFIRMATIONS ───────────────────────────────────────
            contains(cmd, "pendiente") &&
            (contains(cmd, "confirmar") || contains(cmd, "confirmación") || contains(cmd, "confirmacion")) ->
                handleNlpPendingConfirmations()

            // ── RESERVATION LIST with names (also by time: "reservas a las 22") ──
            (contains(cmd, "qué reservas") || contains(cmd, "que reservas") ||
             contains(cmd, "lista de reservas") ||
             (contains(cmd, "reservas") &&
              (contains(cmd, "tengo") || contains(cmd, "cuáles") || contains(cmd, "cuales"))) ||
             (contains(cmd, "reservas") && extractTime(cmd) != null)) &&
            !isCreationIntent(cmd) ->
                handleNlpReservationList(cmd)

            // ── TABLE STATUS ────────────────────────────────────────────────
            isAbout(cmd, "mesas libres", "mesas disponibles", "cuántas libres", "hay libres") ||
            (contains(cmd, "libre") && contains(cmd, "mesa")) -> {
                val av = tables.count { it.status == "available" }
                val oc = tables.count { it.status == "occupied" }
                val re = tables.count { it.status == "reserved" }
                "$av libres, $oc ocupadas, $re reservadas."
            }
            isAbout(cmd, "mesas ocupadas", "cuántas ocupadas") ||
            (contains(cmd, "ocupad") && contains(cmd, "mesa")) ->
                "${tables.count { it.status == "occupied" }} mesas ocupadas ahora."
            isAbout(cmd, "cuántas mesas", "mesas hay", "total mesas") ->
                "${tables.size} mesas en total. ${tables.count { it.status == "available" }} libres."

            // ── COUNT today's reservations (simple) ─────────────────────────
            (contains(cmd, "reserva") && contains(cmd, "hoy") && !isCreationIntent(cmd)) -> {
                try {
                    val list = reservationRepo.getReservationsByDate(todayStr)
                    "${list.size} reservas para hoy."
                } catch (_: Exception) { "No pude consultar las reservas." }
            }
            contains(cmd, "reserva") && contains(cmd, "mañana") && !isCreationIntent(cmd) -> {
                try {
                    val list = reservationRepo.getReservationsByDate(today.plus(1, DateTimeUnit.DAY).toString())
                    "Mañana hay ${list.size} reservas."
                } catch (_: Exception) { "No pude consultar las reservas de mañana." }
            }

            // ── SEARCH by phone ─────────────────────────────────────────────
            (contains(cmd, "teléfono") || contains(cmd, "telefono") ||
             (contains(cmd, "busca") && Regex("""\d{6,}""").containsMatchIn(cmd))) ->
                handleNlpSearchByPhone(cmd)

            // ── AVAILABILITY: "hay mesa para N personas mañana a las 21" ────
            (contains(cmd, "hay") || contains(cmd, "disponible") ||
             contains(cmd, "disponibles") || contains(cmd, "queda")) &&
            (contains(cmd, "mesa") || contains(cmd, "sitio")) &&
            extractNumber(cmd) != null ->
                handleNlpAvailability(cmd)

            // ── RESERVATION CREATION (multi-turn) ───────────────────────────
            isCreationIntent(cmd) -> {
                val initial = extractReservationFields(cmd)
                reservationDraft = initial
                askNextField(initial)
            }

            // ── STATUS SUMMARY ──────────────────────────────────────────────
            isAbout(cmd, "estado", "resumen", "cómo está", "cómo va", "qué tal", "situación") -> {
                val av = tables.count { it.status == "available" }
                val oc = tables.count { it.status == "occupied" }
                try {
                    val re = reservationRepo.getReservationsByDate(todayStr).size
                    "$oc ocupadas, $av libres, $re reservas hoy."
                } catch (_: Exception) { "$oc ocupadas, $av libres." }
            }

            isAbout(cmd, "ayuda", "qué puedes", "qué sabes", "comandos") ->
                "Puedo: mesas libres, reservas de hoy, lista de reservas, buscar o cancelar por nombre, reserva para Pedro…"

            else ->
                "No entendí. Prueba: «mesas libres», «reservas de hoy» o «reserva para Pedro, 4 personas a las 21»."
        }
    }

    // ── NLP: list reservations with names ────────────────────────────────────

    private suspend fun handleNlpReservationList(cmd: String): String {
        val date = extractDate(cmd) ?: todayStr
        val displayDate = if (date == todayStr) "hoy" else formatDateSpanish(date)
        return try {
            val full = reservationRepo.getReservationsByDate(date)
            if (full.isEmpty()) return "No hay reservas para $displayDate."
            val askedTime = extractTime(cmd)
            val list = if (askedTime != null) {
                val hh = askedTime.take(2)
                full.filter { it.time.take(2) == hh }
            } else full
            if (askedTime != null && list.isEmpty()) return "No hay reservas a las $askedTime."
            val sorted = list.sortedBy { it.time }
            if (sorted.size <= 4) {
                val names = sorted.joinToString(", ") { "${it.guest_name} a las ${it.time.take(5)}" }
                "${sorted.size} ${if (sorted.size == 1) "reserva" else "reservas"} $displayDate: $names."
            } else {
                val names = sorted.take(3).joinToString(", ") { "${it.guest_name} a las ${it.time.take(5)}" }
                "${sorted.size} reservas $displayDate. Primeras: $names…"
            }
        } catch (_: Exception) { "No pude consultar las reservas." }
    }

    // ── NLP: next arriving reservation today ─────────────────────────────────

    private suspend fun handleNlpNextArrival(): String {
        return try {
            val list = reservationRepo.getReservationsByDate(todayStr)
            val cal = java.util.Calendar.getInstance()
            val nowMinutes = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 +
                             cal.get(java.util.Calendar.MINUTE)
            val next = list
                .filter { r ->
                    val parts = r.time.split(":")
                    (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 60 +
                    (parts.getOrNull(1)?.toIntOrNull() ?: 0) >= nowMinutes
                }
                .minByOrNull { r ->
                    val parts = r.time.split(":")
                    (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 60 +
                    (parts.getOrNull(1)?.toIntOrNull() ?: 0)
                }
            if (next == null) "No hay más reservas para hoy."
            else "${next.guest_name}, ${next.party_size} ${if (next.party_size == 1) "persona" else "personas"}, a las ${next.time.take(5)}."
        } catch (_: Exception) { "No pude consultar las reservas." }
    }

    // ── NLP: total comensales tonight ─────────────────────────────────────────

    private suspend fun handleNlpComensalesCount(): String {
        return try {
            val list = reservationRepo.getReservationsByDate(todayStr)
            val total = list.sumOf { it.party_size }
            "$total personas en ${list.size} reservas para hoy."
        } catch (_: Exception) { "No pude calcular el total." }
    }

    // ── NLP: table by capacity ────────────────────────────────────────────────

    private fun handleNlpTableByCapacity(cmd: String): String {
        val n = extractNumber(cmd) ?: return "No entendí para cuántas personas."
        val available = tables.filter { it.status == "available" && (it.capacity ?: 0) >= n }
        return if (available.isEmpty()) {
            val any = tables.filter { (it.capacity ?: 0) >= n }
            if (any.isEmpty()) "No tenemos mesa para $n personas."
            else "No hay mesas libres para $n personas ahora (${any.size} con esa capacidad)."
        } else {
            val best = available.minByOrNull { it.capacity ?: 99 }
            "${available.size} ${if (available.size == 1) "mesa libre" else "mesas libres"} para $n personas." +
                if (best != null) " Mesa ${best.label} disponible." else ""
        }
    }

    // ── NLP: pending confirmations ────────────────────────────────────────────

    private suspend fun handleNlpPendingConfirmations(): String {
        return try {
            val list = reservationRepo.getReservationsByDate(todayStr)
            val pending = list.filter { it.status == "pending" }
            if (pending.isEmpty()) return "No hay reservas pendientes de confirmar hoy."
            val names = pending.take(3).joinToString(", ") { it.guest_name }
            "${pending.size} ${if (pending.size == 1) "pendiente" else "pendientes"}: $names${if (pending.size > 3) "…" else ""}."
        } catch (_: Exception) { "No pude consultar las reservas." }
    }

    // ── NLP: cancel by name ───────────────────────────────────────────────────

    private suspend fun handleNlpCancelByName(cmd: String): String {
        val name = extractName(cmd) ?: return "No entendí el nombre. ¿Qué reserva cancelo?"
        return try {
            val list = reservationRepo.getReservationsByDate(todayStr)
            val matches = list.filter { it.guest_name.lowercase().contains(name.lowercase()) }
            when {
                matches.isEmpty() -> "No encontré reserva de $name para hoy."
                matches.size == 1 -> {
                    pendingCancellation = matches[0]
                    "¿Cancelo la reserva de ${matches[0].guest_name}, ${matches[0].party_size} personas a las ${matches[0].time.take(5)}?"
                }
                else -> {
                    val opts = matches.take(3).joinToString(", ") { "${it.guest_name} a las ${it.time.take(5)}" }
                    "${matches.size} reservas para «$name»: $opts. Sé más específico."
                }
            }
        } catch (_: Exception) { "No pude buscar la reserva." }
    }

    private suspend fun handleNlpCancellationConfirmation(
        cmd: String,
        res: com.mesamanager.native_app.data.model.Reservation,
    ): String {
        return when {
            isConfirmation(cmd) -> {
                pendingCancellation = null
                try {
                    reservationRepo.cancelReservation(res.id)
                    "Reserva de ${res.guest_name} cancelada."
                } catch (e: Exception) {
                    "No pude cancelar: ${e.message?.take(60)}"
                }
            }
            isDenial(cmd) -> {
                pendingCancellation = null
                "De acuerdo, no se cancela."
            }
            else -> "Di «sí» para confirmar o «no» para cancelar la reserva de ${res.guest_name}."
        }
    }

    // ── NLP: search by name ───────────────────────────────────────────────────

    private suspend fun handleNlpSearchByName(cmd: String): String {
        val name = extractName(cmd) ?: return "No entendí el nombre. ¿A quién buscas?"
        return try {
            val results = (0..6).flatMap { i ->
                reservationRepo.getReservationsByDate(today.plus(i, DateTimeUnit.DAY).toString())
                    .filter { it.guest_name.lowercase().contains(name.lowercase()) }
            }
            when {
                results.isEmpty() -> "No encontré reserva de $name en los próximos 7 días."
                results.size == 1 -> {
                    val r = results[0]
                    "${r.guest_name}, ${formatDraftDate(r.date)} a las ${r.time.take(5)}, ${r.party_size} personas, ${statusLabel(r.status)}."
                }
                else -> {
                    val opts = results.take(3).joinToString(", ") { "${it.guest_name} ${formatDraftDate(it.date)} a las ${it.time.take(5)}" }
                    "${results.size} resultados para «$name»: $opts."
                }
            }
        } catch (_: Exception) { "No pude buscar la reserva." }
    }

    private fun statusLabel(status: String) = when (status) {
        "confirmed"  -> "confirmada"
        "pending"    -> "pendiente"
        "seated"     -> "en mesa"
        "completed"  -> "completada"
        "cancelled"  -> "cancelada"
        "no_show"    -> "no presentado"
        else         -> status
    }

    private fun isCreationIntent(cmd: String) =
        contains(cmd, "nueva reserva") || contains(cmd, "quiero reservar") ||
        contains(cmd, "hacer una reserva") || contains(cmd, "quiero hacer una") ||
        ((contains(cmd, "reserva") || contains(cmd, "crea") || contains(cmd, "apunta") || contains(cmd, "anota")) &&
         (contains(cmd, "persona") || contains(cmd, "para ") || extractNumber(cmd) != null))

    private fun handleLegacyReservationCreation(cmd: String): String {
        val name = extractName(cmd) ?: return "No entendí el nombre. Di: reserva para Juan, 4 personas a las 21"
        val size = extractNumber(cmd) ?: return "No entendí cuántas personas. ¿Para cuántas?"
        val time = extractTime(cmd) ?: return "No entendí la hora. ¿A qué hora?"
        val date = extractDate(cmd) ?: todayStr
        val displayDate = if (date == todayStr) "hoy" else formatDateSpanish(date)
        pendingReservation = PendingReservation(name, size, date, time)
        return "¿Confirmo reserva para $name, $size ${if (size == 1) "persona" else "personas"} $displayDate a las $time?"
    }

    private suspend fun handleLegacyConfirmation(cmd: String, pending: PendingReservation): String {
        val isYes = isConfirmation(cmd)
        val isNo  = isDenial(cmd)
        return when {
            isYes -> {
                pendingReservation = null
                try {
                    reservationRepo.createReservation(ReservationPayload(
                        guest_name = pending.name,
                        party_size = pending.size,
                        date = pending.date,
                        time = pending.time,
                    ))
                    "Hecho. Reserva para ${pending.name}, ${pending.size} personas a las ${pending.time} guardada"
                } catch (e: Exception) {
                    "No pude guardar la reserva: ${e.message?.take(60)}"
                }
            }
            isNo -> { pendingReservation = null; "De acuerdo, reserva cancelada" }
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

    // ── AND-005: reservation draft helpers ───────────────────────────────────

    private fun extractReservationFields(text: String): ReservationDraft = ReservationDraft(
        name         = extractNameForDraft(text),
        date         = extractDate(text),
        time         = extractTime(text),
        guests       = extractNumber(text),
        tableNumbers = extractTableNumbers(text),
    )

    /** Like extractName but also recognises "a nombre de [name]". */
    private fun extractNameForDraft(text: String): String? {
        val nombreRe = Regex("""a\s+nombre\s+de\s+([A-Za-záéíóúàèìòùäëïöüÁÉÍÓÚÑñ][A-Za-záéíóúàèìòùäëïöüÁÉÍÓÚÑñ\s]{1,30})""")
        nombreRe.find(text)?.let {
            return it.groupValues[1].trim().split(" ").take(2)
                .joinToString(" ").replaceFirstChar { c -> c.uppercase() }
        }
        return extractName(text)
    }

    private fun extractTableNumbers(text: String): List<Int> =
        Regex("""mesa\s+(\d+)""").findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()

    private fun resolveTableId(tableNumber: Int?): String? =
        tables.find { it.label == tableNumber?.toString() }?.id

    private fun resolveTableIds(numbers: List<Int>): List<String> =
        numbers.mapNotNull { n -> tables.find { it.label == n.toString() }?.id }

    private fun formatDraftDate(date: String): String = when (date) {
        todayStr -> "hoy"
        today.plus(1, DateTimeUnit.DAY).toString() -> "mañana"
        else -> formatDateSpanish(date)
    }

    // ── AND-005: multi-turn reservation state machine ─────────────────────────

    private suspend fun handleReservationCollection(cmd: String, draft: ReservationDraft): String {
        // Explicit cancellation
        if (isDenial(cmd) && (contains(cmd, "cancela") || contains(cmd, "olvida") || contains(cmd, "para"))) {
            reservationDraft = null
            return "Reserva cancelada."
        }

        // Confirmation when all required fields are ready
        if (isConfirmation(cmd) &&
            draft.name != null && draft.date != null && draft.time != null && draft.guests != null) {
            reservationDraft = null
            return try {
                val tableIds = resolveTableIds(draft.tableNumbers).takeIf { it.isNotEmpty() }
                reservationRepo.createReservation(ReservationPayload(
                    guest_name  = draft.name,
                    party_size  = draft.guests,
                    date        = draft.date,
                    time        = draft.time,
                    table_id    = if (tableIds?.size == 1) tableIds[0] else null,
                    table_ids   = if ((tableIds?.size ?: 0) > 1) tableIds else null,
                    notes       = draft.notes,
                ))
                val tablePart = if (draft.tableNumbers.isNotEmpty())
                    ", mesa ${draft.tableNumbers.joinToString(" y ")}" else ""
                "Hecho. Reserva para ${draft.name}, ${draft.guests} ${if (draft.guests == 1) "persona" else "personas"}, ${formatDraftDate(draft.date)} a las ${draft.time}$tablePart."
            } catch (e: Exception) {
                "No pude guardar la reserva: ${e.message?.take(60)}"
            }
        }

        // Extract new fields from this utterance and merge into draft
        val extracted = extractReservationFields(cmd)
        val updated = draft.copy(
            name         = extracted.name         ?: draft.name,
            date         = extracted.date         ?: draft.date,
            time         = extracted.time         ?: draft.time,
            guests       = extracted.guests       ?: draft.guests,
            tableNumbers = if (extracted.tableNumbers.isNotEmpty()) extracted.tableNumbers else draft.tableNumbers,
        )

        return askNextField(updated)
    }

    private fun askNextField(draft: ReservationDraft): String {
        reservationDraft = draft
        return when {
            draft.name   == null -> "¿A nombre de quién?"
            draft.date   == null -> "¿Para qué día?"
            draft.time   == null -> "¿A qué hora?"
            draft.guests == null -> "¿Cuántas personas?"
            else -> {
                val tablePart = if (draft.tableNumbers.isNotEmpty())
                    ", mesa ${draft.tableNumbers.joinToString(" y ")}" else ""
                "Reserva para ${draft.name}, ${draft.guests} ${if (draft.guests == 1) "persona" else "personas"}, ${formatDraftDate(draft.date!!)} a las ${draft.time}$tablePart. ¿Lo confirmo?"
            }
        }
    }

    // ── AND-005: search by phone ──────────────────────────────────────────────

    private suspend fun handleNlpSearchByPhone(cmd: String): String {
        val phone = Regex("""\d{6,}""").find(cmd)?.value
            ?: return "No entendí el número de teléfono."
        return try {
            val results = (0..6).flatMap { i ->
                reservationRepo.getReservationsByDate(today.plus(i, DateTimeUnit.DAY).toString())
                    .filter { it.guest_phone?.contains(phone) == true }
            }
            when {
                results.isEmpty() -> "No encontré reserva con el teléfono $phone."
                results.size == 1 -> {
                    val r = results[0]
                    "${r.guest_name}, ${formatDraftDate(r.date)} a las ${r.time.take(5)}, ${r.party_size} ${if (r.party_size == 1) "persona" else "personas"}."
                }
                else -> "${results.size} reservas con ese teléfono. Primera: ${results[0].guest_name} ${formatDraftDate(results[0].date)} a las ${results[0].time.take(5)}."
            }
        } catch (_: Exception) { "No pude buscar por teléfono." }
    }

    // ── AND-005: availability check ───────────────────────────────────────────

    private suspend fun handleNlpAvailability(cmd: String): String {
        val guests = extractNumber(cmd) ?: return "No entendí para cuántas personas."
        val date = extractDate(cmd) ?: todayStr
        val time = extractTime(cmd)
        val displayDate = formatDraftDate(date)

        val candidates = tables.filter { (it.capacity ?: 0) >= guests }
        if (candidates.isEmpty()) return "No hay mesas con capacidad para $guests personas."

        return try {
            val reservations = reservationRepo.getReservationsByDate(date)
            val occupiedIds = if (time != null) {
                val hh = time.take(2)
                reservations
                    .filter { it.time.take(2) == hh && it.status !in listOf("cancelled", "no_show") }
                    .mapNotNull { it.table_id }
                    .toSet()
            } else emptySet()

            val available = candidates.filter { it.id !in occupiedIds && it.status != "occupied" }
            if (available.isEmpty()) {
                "No hay mesas libres para $guests personas $displayDate${if (time != null) " a las $time" else ""}."
            } else {
                val list = available.take(3).joinToString(", ") { "mesa ${it.label} (${it.capacity} pax)" }
                "${available.size} ${if (available.size == 1) "mesa disponible" else "mesas disponibles"} para $guests personas $displayDate${if (time != null) " a las $time" else ""}: $list."
            }
        } catch (_: Exception) {
            val available = candidates.filter { it.status == "available" }
            if (available.isEmpty()) "No hay mesas libres para $guests personas ahora."
            else "${available.size} ${if (available.size == 1) "mesa disponible" else "mesas disponibles"}: ${available.take(3).joinToString(", ") { "mesa ${it.label}" }}."
        }
    }

    override fun onCleared() {
        super.onCleared()
        localProvider.unloadModel()
        tts?.stop()
        tts?.shutdown()
    }
}
