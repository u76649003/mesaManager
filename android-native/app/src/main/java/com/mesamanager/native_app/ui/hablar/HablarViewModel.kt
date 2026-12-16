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
import com.mesamanager.native_app.util.SafeErrors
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

        val wake = VoiceNlp.matchWakeWord(text, aiSettings.assistantName)
        if (wake.otherName) {
            // «Oye Pepe» when the assistant is «Mesa»: not for us — ignore silently
            mode.value = VoiceMode.IDLE
            return
        }
        val command = wake.command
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
                SafeErrors.log(TAG, "routeCommand failed", e)
                SafeErrors.userMessage(e)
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
            SafeErrors.log(TAG, "AI pipeline error — falling back to local NLP", e)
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
                Log.w(TAG, "AI error: ${SafeErrors.redact(response.message).take(200)}")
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

    private fun isConfirmation(text: String) = VoiceNlp.isConfirmation(text)

    private fun isDenial(text: String) = VoiceNlp.isDenial(text)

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

            // ── SEARCH by phone (before name: «busca la reserva del 600 555 666») ──
            // (a creation phrase that includes a phone is still a creation, not a search)
            (contains(cmd, "busca") && VoiceNlp.extractPhoneDigits(cmd) != null) ||
            ((contains(cmd, "teléfono") || contains(cmd, "móvil") || VoiceNlp.extractPhoneDigits(cmd) != null) &&
             !isCreationIntent(cmd)) ->
                handleNlpSearchByPhone(cmd)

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
            // C9: «a las 21:30» filters by exact minute; «a las 21» by hour
            val askedTime = VoiceNlp.extractTime(cmd)
            val list = if (askedTime != null) full.filter { VoiceNlp.timeMatches(it.time, askedTime) } else full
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
                    "No pude cancelar. ${SafeErrors.userMessage(e)}"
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
        // C10: the date is extracted apart from the name («para Anaqa mañana» → Anaqa + mañana)
        val name = extractName(cmd, allowDe = true) ?: return "No entendí el nombre. ¿A quién buscas?"
        val date = extractDate(cmd)
        val days = if (date != null) listOf(date) else (0..6).map { today.plus(it, DateTimeUnit.DAY).toString() }
        val needle = VoiceNlp.fold(name)
        return try {
            val results = days.flatMap { d ->
                reservationRepo.getReservationsByDate(d)
                    .filter { VoiceNlp.fold(it.guest_name).contains(needle) }
            }.sortedWith(compareBy({ it.date }, { it.time }))
            val where = if (date != null) formatDraftDate(date) else "en los próximos 7 días"
            when {
                results.isEmpty() -> "No encontré reserva de $name $where."
                results.size == 1 -> {
                    val r = results[0]
                    "${r.guest_name}, ${formatDraftDate(r.date)} a las ${r.time.take(5)}, ${r.party_size} personas, ${statusLabel(r.status)}."
                }
                else -> {
                    val opts = results.take(3).joinToString(", ") { "${it.guest_name} ${formatDraftDate(it.date)} a las ${it.time.take(5)}" }
                    "${results.size} resultados para «$name»: $opts."
                }
            }
        } catch (e: Exception) {
            SafeErrors.log(TAG, "searchByName", e)
            "No pude buscar la reserva. ${SafeErrors.userMessage(e)}"
        }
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
                    "No pude guardar la reserva. ${SafeErrors.userMessage(e)}"
                }
            }
            isNo -> { pendingReservation = null; "De acuerdo, reserva cancelada" }
            else -> "Di «sí» para confirmar o «no» para cancelar la reserva de ${pending.name}"
        }
    }

    // ── Legacy extraction helpers ─────────────────────────────────────────────

    private fun extractName(text: String, allowDe: Boolean = false): String? = VoiceNlp.extractName(text, allowDe)

    private fun extractNumber(text: String): Int? = VoiceNlp.extractGuests(text)

    private fun extractTime(text: String): String? = VoiceNlp.extractTime(text)?.hhmm

    private fun extractDate(text: String): String? = VoiceNlp.extractDate(text, today)?.toString()

    private fun isAbout(text: String, vararg keywords: String) = keywords.any { contains(text, it) }
    /** Accent-insensitive substring match («olvídalo» == «olvidalo»). */
    private fun contains(text: String, kw: String) = VoiceNlp.fold(text).contains(VoiceNlp.fold(kw))

    private fun formatDateSpanish(date: String): String {
        return try {
            val d = kotlinx.datetime.LocalDate.parse(date)
            val months = listOf("", "enero", "febrero", "marzo", "abril", "mayo", "junio",
                "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")
            "el ${d.dayOfMonth} de ${months[d.monthNumber]}"
        } catch (_: Exception) { date }
    }

    // ── AND-005: reservation draft helpers ───────────────────────────────────

    private fun extractReservationFields(text: String): ReservationDraft =
        VoiceNlp.extractReservationFields(text, today)

    /** Resolves spoken table numbers to table ids. Returns (ids, numbers not found). */
    private fun resolveTableIds(numbers: List<Int>): Pair<List<String>, List<Int>> {
        val ids = mutableListOf<String>()
        val missing = mutableListOf<Int>()
        for (n in numbers) {
            val t = tables.firstOrNull { it.label.trim() == n.toString() }
                ?: tables.firstOrNull { VoiceNlp.labelMatches(it.label, n) }
            if (t != null) ids += t.id else missing += n
        }
        return ids to missing
    }

    private fun formatDraftDate(date: String): String = when (date) {
        todayStr -> "hoy"
        today.plus(1, DateTimeUnit.DAY).toString() -> "mañana"
        else -> formatDateSpanish(date)
    }

    // ── AND-005: multi-turn reservation state machine ─────────────────────────

    private suspend fun handleReservationCollection(cmd: String, draft: ReservationDraft): String {
        val step = VoiceNlp.draftStep(draft, cmd, today)
        if (step is DraftStep.Cancel) {
            // C8: discard the draft; a later «sí» finds no draft and creates nothing
            reservationDraft = null
            return "De acuerdo, no guardo la reserva."
        }
        if (step is DraftStep.Continue) return askNextField(step.draft)

        // DraftStep.Save — all required fields ready and confirmed
        if (draft.tableNumbers.isNotEmpty() && tables.isEmpty()) {
            try { tables = floorRepo.getAllTables() } catch (e: Exception) { SafeErrors.log(TAG, "getAllTables", e) }
        }
        val (tableIds, missing) = resolveTableIds(draft.tableNumbers)
        if (missing.isNotEmpty()) {
            val kept = draft.copy(tableNumbers = draft.tableNumbers - missing.toSet())
            reservationDraft = kept
            val which = missing.joinToString(" y ")
            return "No encuentro la mesa $which. " + askNextField(kept)
        }
        reservationDraft = null
        return try {
            reservationRepo.createReservation(ReservationPayload(
                guest_name  = draft.name!!,
                party_size  = draft.guests!!,
                date        = draft.date!!,
                time        = draft.time!!,
                // table_id kept for single table (compatible with the RPC before 20261216);
                // table_ids always sent so the RPC links every table (group for 2+).
                table_id    = tableIds.singleOrNull(),
                table_ids   = tableIds.takeIf { it.isNotEmpty() },
                notes       = draft.notes,
            ))
            val tablePart = if (draft.tableNumbers.isNotEmpty())
                ", ${if (draft.tableNumbers.size == 1) "mesa" else "mesas"} ${draft.tableNumbers.joinToString(" y ")}" else ""
            "Hecho. Reserva para ${draft.name}, ${draft.guests} ${if (draft.guests == 1) "persona" else "personas"}, ${formatDraftDate(draft.date)} a las ${draft.time}$tablePart."
        } catch (e: Exception) {
            SafeErrors.log(TAG, "createReservation (draft) failed", e)
            "No pude guardar la reserva. ${SafeErrors.userMessage(e)}"
        }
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
                    ", ${if (draft.tableNumbers.size == 1) "mesa" else "mesas"} ${draft.tableNumbers.joinToString(" y ")}" else ""
                "Reserva para ${draft.name}, ${draft.guests} ${if (draft.guests == 1) "persona" else "personas"}, ${formatDraftDate(draft.date!!)} a las ${draft.time}$tablePart. ¿Lo confirmo?"
            }
        }
    }

    // ── AND-005: search by phone ──────────────────────────────────────────────

    private suspend fun handleNlpSearchByPhone(cmd: String): String {
        // C11: «600 555 666», «600-555-666», «+34 600 555 666» → digits only
        val phone = VoiceNlp.extractPhoneDigits(cmd)
            ?: return "No entendí el número de teléfono."
        return try {
            val results = (0..6).flatMap { i ->
                reservationRepo.getReservationsByDate(today.plus(i, DateTimeUnit.DAY).toString())
                    .filter { VoiceNlp.phoneMatches(it.guest_phone, phone) }
            }.sortedWith(compareBy({ it.date }, { it.time }))
            // Shared phone: every reservation is listed, not only the first one
            VoiceNlp.describePhoneResults(results) { formatDraftDate(it) }
        } catch (e: Exception) {
            SafeErrors.log(TAG, "searchByPhone", e)
            "No pude buscar por teléfono. ${SafeErrors.userMessage(e)}"
        }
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
            // C9: overlap by minutes (21:30 + 90 min), not by hour
            val occupiedIds = if (time != null) {
                val start = VoiceNlp.storedMinutes(time)
                reservations
                    .filter { r ->
                        val rs = VoiceNlp.storedMinutes(r.time)
                        r.status !in listOf("cancelled", "no_show", "completed") &&
                            start < rs + r.duration_minutes && rs < start + 90
                    }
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
