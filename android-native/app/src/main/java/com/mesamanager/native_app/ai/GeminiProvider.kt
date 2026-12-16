package com.mesamanager.native_app.ai

import com.mesamanager.native_app.util.SafeErrors

import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.UUID

private const val TAG = "GeminiProvider"
private const val CHAT_TIMEOUT_MS = 20_000L

/**
 * AI provider that calls Google Gemini via its OpenAI-compatible endpoint:
 *   https://generativelanguage.googleapis.com/v1beta/openai/chat/completions
 *
 * API key comes from BuildConfig.GEMINI_API_KEY (local.properties gemini.api_key)
 * or from AISettings (user-overridable at runtime).
 */
class GeminiProvider(
    private val settings: AISettings,
) : AIProvider {

    override val name = "GeminiProvider"

    private val http = HttpClient(Android) {
        engine { socketTimeout = CHAT_TIMEOUT_MS.toInt() }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile private var cancelled = false

    override fun cancel() { cancelled = true }

    override suspend fun isAvailable(): Boolean = settings.geminiEnabled

    override suspend fun chat(request: AIRequest): AIResponse {
        cancelled = false
        val apiKey = settings.geminiApiKey
        if (apiKey.isBlank()) return AIResponse.Error("No Gemini API key configured")

        return try {
            val body = buildRequestJson(request, settings.geminiModel)
            Log.d(TAG, "→ Gemini ${settings.geminiModel} (${request.messages.size} msgs, ${request.tools.size} tools)")

            val responseText = withTimeoutOrNull(CHAT_TIMEOUT_MS) {
                val resp = http.post(GEMINI_ENDPOINT) {
                    contentType(ContentType.Application.Json)
                    header("Authorization", "Bearer $apiKey")
                    setBody(body)
                }
                resp.bodyAsText()
            } ?: return AIResponse.Error("Gemini timeout after ${CHAT_TIMEOUT_MS}ms")

            if (cancelled) return AIResponse.Error("Cancelled")

            Log.d(TAG, "← Gemini response: ${responseText.take(300)}")
            parseOpenAIResponse(responseText)
        } catch (e: Exception) {
            SafeErrors.log(TAG, "Gemini error", e)
            AIResponse.Error("Gemini error: ${SafeErrors.redact(e.message).take(200)}", e)
        }
    }

    // ── Build OpenAI-compatible request JSON ──────────────────────────────────

    private fun buildRequestJson(request: AIRequest, model: String): String =
        buildJsonObject {
            put("model", model)
            put("stream", false)
            put("max_tokens", request.maxTokens)
            put("temperature", request.temperature.toDouble())

            putJsonArray("messages") {
                request.messages.forEach { msg ->
                    add(buildJsonObject {
                        put("role", msg.role)
                        put("content", msg.content)
                        if (msg.toolCallId != null) put("tool_call_id", msg.toolCallId)
                        if (msg.toolName != null) put("name", msg.toolName)
                    })
                }
            }

            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    request.tools.forEach { tool ->
                        add(buildJsonObject {
                            put("type", "function")
                            put("function", tool.toJson())
                        })
                    }
                }
                put("tool_choice", "auto")
            }
        }.toString()

    // ── Parse OpenAI-format response ──────────────────────────────────────────

    private fun parseOpenAIResponse(responseText: String): AIResponse {
        val root = try {
            json.parseToJsonElement(responseText).jsonObject
        } catch (e: Exception) {
            return AIResponse.Error("Invalid JSON from Gemini: ${SafeErrors.redact(e.message).take(120)}")
        }

        // Check for API-level error
        val error = root["error"]?.jsonObject
        if (error != null) {
            val msg = error["message"]?.jsonPrimitive?.contentOrNull ?: "Gemini API error"
            return AIResponse.Error(msg)
        }

        val choices = root["choices"]?.jsonArray
            ?: return AIResponse.Error("No 'choices' in Gemini response")
        if (choices.isEmpty()) return AIResponse.Error("Empty choices from Gemini")

        val message = choices[0].jsonObject["message"]?.jsonObject
            ?: return AIResponse.Error("No 'message' in Gemini choice")

        // Tool call?
        val toolCalls = message["tool_calls"]?.jsonArray
        if (toolCalls != null && toolCalls.isNotEmpty()) {
            val first = toolCalls[0].jsonObject
            val fn = first["function"]?.jsonObject
                ?: return AIResponse.Error("tool_call missing 'function'")
            val fnName = fn["name"]?.jsonPrimitive?.contentOrNull
                ?: return AIResponse.Error("tool_call missing 'name'")

            if (!ToolRegistry.byName.containsKey(fnName)) {
                Log.w(TAG, "Gemini requested unknown tool: $fnName — treating as text")
                return AIResponse.Text(message["content"]?.jsonPrimitive?.contentOrNull ?: "")
            }

            val argsEl = fn["arguments"]
            val args = parseArguments(argsEl)
            val id = first["id"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString()

            Log.d(TAG, "Tool call: $fnName args=$args")
            return AIResponse.ToolCall(AIToolCall(id = id, name = fnName, arguments = args))
        }

        // Plain text
        val content = message["content"]?.jsonPrimitive?.contentOrNull ?: ""
        return AIResponse.Text(content)
    }

    private fun parseArguments(element: kotlinx.serialization.json.JsonElement?): Map<String, Any?> {
        if (element == null || element is JsonNull) return emptyMap()
        return when (element) {
            is JsonObject -> element.entries.associate { (k, v) -> k to jsonValueToAny(v) }
            is JsonPrimitive -> try {
                val inner = json.parseToJsonElement(element.content)
                if (inner is JsonObject) inner.entries.associate { (k, v) -> k to jsonValueToAny(v) }
                else emptyMap()
            } catch (_: Exception) { emptyMap() }
            else -> emptyMap()
        }
    }

    private fun jsonValueToAny(element: kotlinx.serialization.json.JsonElement): Any? = when (element) {
        is JsonPrimitive -> when {
            element.isString -> element.content
            else -> element.longOrNull ?: element.content.toBooleanStrictOrNull() ?: element.content
        }
        is JsonObject -> element.entries.associate { (k, v) -> k to jsonValueToAny(v) }
        is JsonArray  -> element.map { jsonValueToAny(it) }
        is JsonNull   -> null
    }

    companion object {
        private const val GEMINI_ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    }
}
