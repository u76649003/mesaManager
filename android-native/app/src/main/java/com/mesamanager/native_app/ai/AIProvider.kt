package com.mesamanager.native_app.ai

// ── Shared types ─────────────────────────────────────────────────────────────

data class AIMessage(
    val role: String,       // "system" | "user" | "assistant" | "tool"
    val content: String,
    val toolCallId: String? = null,
    val toolName: String? = null,
)

data class AIToolCall(
    val id: String = "",
    val name: String,
    val arguments: Map<String, Any?>,
)

sealed class AIResponse {
    data class Text(val content: String) : AIResponse()
    data class ToolCall(val call: AIToolCall) : AIResponse()
    data class Error(val message: String, val cause: Throwable? = null) : AIResponse()
}

data class AIRequest(
    val messages: List<AIMessage>,
    val tools: List<ToolDefinition> = emptyList(),
    val maxTokens: Int = 512,
    val temperature: Float = 0.3f,
)

// ── Provider interface ────────────────────────────────────────────────────────

interface AIProvider {
    val name: String
    suspend fun isAvailable(): Boolean
    suspend fun chat(request: AIRequest): AIResponse
    fun cancel()
}

class NoAIProviderAvailableException(message: String = "No AI provider is available") : Exception(message)
