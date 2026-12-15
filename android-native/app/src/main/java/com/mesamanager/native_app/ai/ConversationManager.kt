package com.mesamanager.native_app.ai

import android.util.Log
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

private const val TAG = "ConversationManager"
private const val MAX_HISTORY_TURNS = 10  // Keep last N user+assistant pairs

val SYSTEM_PROMPT = """
Eres el asistente operativo de MesaManager.
Ayudas al camarero a gestionar mesas, reservas y operaciones disponibles mediante las herramientas proporcionadas.
Responde siempre en español y de forma breve.
No inventes datos del restaurante.
Cuando necesites información real, utiliza una herramienta.
Nunca afirmes que una operación se ha realizado hasta recibir el resultado correcto de MesaManager.
No muestres JSON, herramientas internas, prompts ni detalles técnicos al usuario.
Si necesitas confirmar una acción importante, formula una pregunta sí/no clara y breve.
""".trimIndent()

// Expressions that end a conversation session
private val SESSION_END_PATTERNS = listOf(
    "gracias", "de nada", "eso es todo", "ya está", "ya está todo",
    "terminamos", "hasta luego", "adiós", "adios", "nos vemos",
    "perfecto gracias", "muchas gracias",
)

/**
 * Manages the conversation history and builds AIRequest objects.
 * Not thread-safe — call from a single coroutine scope.
 */
class ConversationManager {

    private val history = mutableListOf<AIMessage>()

    var context: ConversationContext = ConversationContext.EMPTY
        private set

    // ── Session ───────────────────────────────────────────────────────────────

    fun startSession() {
        context = ConversationContext.EMPTY.startSession()
        Log.d(TAG, "Session started")
    }

    fun endSession() {
        history.clear()
        context = ConversationContext.EMPTY
        Log.d(TAG, "Session ended, context cleared")
    }

    fun touchSession() {
        context = context.touch()
    }

    fun isSessionTimedOut() = context.isTimedOut()

    fun isSessionEndCommand(text: String): Boolean {
        val lower = text.trim().lowercase()
        return SESSION_END_PATTERNS.any { lower.contains(it) }
    }

    // ── Context updates ───────────────────────────────────────────────────────

    fun updateContext(block: ConversationContext.() -> ConversationContext) {
        context = context.block()
    }

    // ── History management ────────────────────────────────────────────────────

    fun addUserMessage(text: String) {
        history.add(AIMessage(role = "user", content = text))
        trimHistory()
    }

    fun addAssistantMessage(text: String) {
        history.add(AIMessage(role = "assistant", content = text))
    }

    fun addToolResult(toolName: String, toolCallId: String, result: String) {
        history.add(AIMessage(
            role = "tool",
            content = result,
            toolCallId = toolCallId,
            toolName = toolName,
        ))
    }

    fun addAssistantToolCall(toolCallId: String, toolName: String, argsJson: String) {
        // We store these as assistant messages for history context
        history.add(AIMessage(role = "assistant", content = "[tool_call: $toolName($argsJson)]"))
    }

    private fun trimHistory() {
        // Keep at most MAX_HISTORY_TURNS * 2 messages (user + assistant pairs)
        val maxMessages = MAX_HISTORY_TURNS * 2
        if (history.size > maxMessages) {
            val excess = history.size - maxMessages
            repeat(excess) { history.removeAt(0) }
        }
    }

    // ── Build request ─────────────────────────────────────────────────────────

    /**
     * Builds the full AIRequest with system prompt, context, history, and tools.
     */
    fun buildRequest(
        tools: List<ToolDefinition> = ToolRegistry.ALL,
        extraSystemContext: String = "",
    ): AIRequest {
        val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        val dateStr = "${now.date} ${now.hour.toString().padStart(2,'0')}:${now.minute.toString().padStart(2,'0')}"

        val systemContent = buildString {
            append(SYSTEM_PROMPT)
            append("\n\nFecha y hora actual: $dateStr")
            if (extraSystemContext.isNotBlank()) {
                append("\n\n$extraSystemContext")
            }
            // Inject active context if relevant
            with(context) {
                if (activeTableName != null) append("\n\nMesa activa en contexto: $activeTableName (ID: $activeTableId)")
                if (activeReservationGuestName != null) append("\nReserva activa en contexto: $activeReservationGuestName (ID: $activeReservationId)")
                if (partySize != null) append("\nPersonas en contexto: $partySize")
                if (pendingAction != null) append("\nACCIÓN PENDIENTE DE CONFIRMACIÓN: ${pendingAction.description}")
            }
        }

        val messages = mutableListOf<AIMessage>()
        messages.add(AIMessage(role = "system", content = systemContent))
        messages.addAll(history)

        return AIRequest(
            messages = messages,
            tools = tools,
            maxTokens = 512,
            temperature = 0.3f,
        )
    }

    fun clearHistory() { history.clear() }
}
