package com.mesamanager.native_app.ai

import com.mesamanager.native_app.util.SafeErrors

import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

private const val TAG = "OllamaProvider"
private const val CONNECT_TIMEOUT_MS = 5_000L
private const val CHAT_TIMEOUT_MS = 30_000L

class OllamaProvider(
    private val settings: AISettings,
) : AIProvider {

    override val name = "OllamaProvider"

    private val http = HttpClient(Android) {
        engine {
            connectTimeout = CONNECT_TIMEOUT_MS.toInt()
            socketTimeout = CHAT_TIMEOUT_MS.toInt()
        }
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile private var cancelled = false

    override fun cancel() { cancelled = true }

    override suspend fun isAvailable(): Boolean {
        if (!settings.ollamaEnabled) return false
        return try {
            val url = "${settings.ollamaUrl}/api/tags"
            val result = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                http.get(url)
            }
            result != null
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun chat(request: AIRequest): AIResponse {
        cancelled = false
        return try {
            val body = buildRequestJson(request, settings.ollamaModel)
            Log.d(TAG, "→ Ollama request (${settings.ollamaModel}), ${request.messages.size} messages, ${request.tools.size} tools")

            val responseText = withTimeoutOrNull(CHAT_TIMEOUT_MS) {
                val resp = http.post("${settings.ollamaUrl}/api/chat") {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
                resp.bodyAsText()
            } ?: return AIResponse.Error("Ollama timeout after ${CHAT_TIMEOUT_MS}ms")

            if (cancelled) return AIResponse.Error("Cancelled")

            Log.d(TAG, "← Ollama response: ${responseText.take(300)}")
            parseResponse(responseText)
        } catch (e: Exception) {
            SafeErrors.log(TAG, "Ollama error", e)
            AIResponse.Error("Ollama error: ${SafeErrors.redact(e.message).take(200)}", e)
        }
    }

    // ── Build request JSON ────────────────────────────────────────────────────

    private fun buildRequestJson(request: AIRequest, model: String): String {
        val obj = buildJsonObject {
            put("model", model)
            put("stream", false)
            put("options", buildJsonObject {
                put("temperature", request.temperature.toDouble())
                put("num_predict", request.maxTokens)
            })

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
                    request.tools.forEach { tool -> add(tool.toJson()) }
                }
            }
        }
        return obj.toString()
    }

    // ── Parse response ────────────────────────────────────────────────────────

    private fun parseResponse(responseText: String): AIResponse {
        val root = try {
            json.parseToJsonElement(responseText).jsonObject
        } catch (e: Exception) {
            return AIResponse.Error("Invalid JSON from Ollama: ${SafeErrors.redact(e.message).take(120)}")
        }

        val message = root["message"]?.jsonObject
            ?: return AIResponse.Error("No 'message' in Ollama response")

        // Check for tool calls first
        val toolCalls = message["tool_calls"]?.jsonArray
        if (toolCalls != null && toolCalls.isNotEmpty()) {
            val first = toolCalls[0].jsonObject
            val fn = first["function"]?.jsonObject
                ?: return AIResponse.Error("tool_call missing 'function'")
            val name = fn["name"]?.jsonPrimitive?.contentOrNull
                ?: return AIResponse.Error("tool_call missing 'name'")

            // Validate tool name against registry
            if (!ToolRegistry.byName.containsKey(name)) {
                Log.w(TAG, "AI requested unknown tool: $name — treating as text")
                return AIResponse.Text(message["content"]?.jsonPrimitive?.contentOrNull ?: "")
            }

            val argsElement = fn["arguments"]
            val args = parseArguments(argsElement)
            val id = first["id"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString()

            Log.d(TAG, "Tool call: $name with args: $args")
            return AIResponse.ToolCall(AIToolCall(id = id, name = name, arguments = args))
        }

        // Plain text response
        val content = message["content"]?.jsonPrimitive?.contentOrNull ?: ""
        return AIResponse.Text(content)
    }

    private fun parseArguments(element: JsonElement?): Map<String, Any?> {
        if (element == null || element is JsonNull) return emptyMap()
        return when (element) {
            is JsonObject -> element.entries.associate { (k, v) -> k to jsonValueToAny(v) }
            is JsonPrimitive -> {
                // Some models return arguments as a JSON string — parse it
                try {
                    val inner = json.parseToJsonElement(element.content)
                    if (inner is JsonObject) inner.entries.associate { (k, v) -> k to jsonValueToAny(v) }
                    else emptyMap()
                } catch (_: Exception) { emptyMap() }
            }
            else -> emptyMap()
        }
    }

    private fun jsonValueToAny(element: JsonElement): Any? = when (element) {
        is JsonPrimitive -> when {
            element.isString -> element.content
            else -> element.longOrNull ?: element.content.toBooleanStrictOrNull() ?: element.content
        }
        is JsonObject -> element.entries.associate { (k, v) -> k to jsonValueToAny(v) }
        is JsonArray -> element.map { jsonValueToAny(it) }
        is JsonNull -> null
    }
}
