package com.mesamanager.native_app.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.util.UUID

/**
 * Bridges MesaManager's provider-agnostic AIRequest/AIResponse to a raw
 * on-device chat model that has NO native function-calling API.
 *
 * - Tools are described in the system prompt and the model is told to reply
 *   with a single JSON object {"tool": "...", "arguments": {...}}.
 * - "tool" role messages are rendered as user messages (most built-in chat
 *   templates — zephyr, llama2, ... — do not know a "tool" role).
 * - The model output is parsed back into AIResponse.ToolCall / Text. Also
 *   accepts Qwen's native <tool_call>{"name":..,"arguments":..}</tool_call>.
 *
 * Pure Kotlin (no Android APIs) so it is covered by JVM unit tests.
 */
object LocalPromptAdapter {

    data class NativeMessage(val role: String, val content: String)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val TOOL_CALL_HISTORY_RE = Regex("""^\[tool_call:\s*([a-zA-Z0-9_]+)\((.*)\)]$""", RegexOption.DOT_MATCHES_ALL)

    // ── Request side ──────────────────────────────────────────────────────────

    fun buildToolInstructions(tools: List<ToolDefinition>): String = buildString {
        if (tools.isEmpty()) return@buildString
        appendLine("HERRAMIENTAS DISPONIBLES:")
        tools.forEach { t ->
            val params = t.params.joinToString(", ") { p ->
                val type = when (p.type) {
                    ParamType.StringType -> "texto"
                    ParamType.IntType -> "número"
                    ParamType.BoolType -> "sí/no"
                }
                val enumPart = p.enum?.let { " [${it.joinToString("|")}]" } ?: ""
                val opt = if (p.required) "" else " opcional"
                "${p.name}: $type$opt$enumPart"
            }
            appendLine("- ${t.name}($params): ${t.description}")
        }
        appendLine()
        appendLine("Para usar una herramienta responde SOLO con una línea JSON, sin texto adicional:")
        appendLine("""{"tool": "nombre_herramienta", "arguments": {"parametro": valor}}""")
        appendLine("Ejemplo: {\"tool\": \"consultar_mesas_libres\", \"arguments\": {\"party_size\": 4}}")
        append("Si no necesitas ninguna herramienta, responde con texto breve en español.")
    }

    /** Converts the AIRequest messages to the (role, content) list sent to llama.cpp. */
    fun toNativeMessages(request: AIRequest): List<NativeMessage> {
        val out = mutableListOf<NativeMessage>()
        val toolText = buildToolInstructions(request.tools)
        var systemSeen = false

        request.messages.forEach { msg ->
            when (msg.role) {
                "system" -> {
                    // Tool list goes FIRST: it is static, while the system prompt ends with
                    // the current time / context. A stable prefix lets llama_jni reuse the KV cache.
                    val content = if (!systemSeen && toolText.isNotEmpty()) "$toolText\n\n${msg.content}" else msg.content
                    if (!systemSeen) out.add(NativeMessage("system", content))
                    else out.add(NativeMessage("user", content))  // templates expect a single leading system msg
                    systemSeen = true
                }
                // Qwen2.5 was trained with tool results as <tool_response> in a user turn;
                // other models just see a clearly delimited block of data.
                "tool" -> out.add(NativeMessage("user", buildString {
                    append("<tool_response>\n")
                    append("Resultado de ${msg.toolName ?: "la herramienta"}: ")
                    append(msg.content.trim())
                    append("\n</tool_response>\n")
                    append("Usando SOLO estos datos, responde a la última pregunta del camarero ")
                    append("en una frase breve en español. No uses JSON.")
                }))
                "assistant" -> {
                    val m = TOOL_CALL_HISTORY_RE.matchEntire(msg.content.trim())
                    val content = if (m != null) {
                        val args = m.groupValues[2].trim().ifEmpty { "{}" }
                        // Qwen2.5 native tool-call markup (also accepted by parseModelOutput).
                        "<tool_call>\n{\"name\": \"${m.groupValues[1]}\", \"arguments\": $args}\n</tool_call>"
                    } else msg.content
                    out.add(NativeMessage("assistant", content))
                }
                else -> out.add(NativeMessage("user", msg.content))
            }
        }
        if (!systemSeen && toolText.isNotEmpty()) out.add(0, NativeMessage("system", toolText))
        return mergeConsecutive(out)
    }

    /** Some templates (e.g. llama2/mistral) reject two consecutive messages with the same role. */
    private fun mergeConsecutive(list: List<NativeMessage>): List<NativeMessage> {
        val merged = mutableListOf<NativeMessage>()
        list.forEach { m ->
            val last = merged.lastOrNull()
            if (last != null && last.role == m.role && m.role != "system") {
                merged[merged.size - 1] = NativeMessage(m.role, last.content + "\n\n" + m.content)
            } else merged.add(m)
        }
        return merged
    }

    // ── Response side ─────────────────────────────────────────────────────────

    fun parseModelOutput(raw: String, tools: List<ToolDefinition>): AIResponse {
        val cleaned = raw
            .replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "")
            .trim()
        if (cleaned.isEmpty()) return AIResponse.Error("Empty response from local model")

        if (tools.isNotEmpty()) {
            val candidate = extractJsonObject(cleaned)
            if (candidate != null) {
                val call = toToolCall(candidate.first, tools)
                if (call != null) return AIResponse.ToolCall(call)
                // JSON that is not a valid tool call: drop it from the spoken text.
                val textOnly = cleaned.removeRange(candidate.second).let(::stripToolMarkup).trim()
                return if (textOnly.isNotEmpty()) AIResponse.Text(textOnly)
                else AIResponse.Error("Local model produced an invalid tool call: ${cleaned.take(120)}")
            }
        }
        val text = stripToolMarkup(cleaned).trim()
        return if (text.isEmpty()) AIResponse.Error("Empty response from local model") else AIResponse.Text(text)
    }

    private fun stripToolMarkup(s: String): String = s
        .replace(Regex("</?tool_call>"), "")
        .replace(Regex("```(json)?"), "")

    /** Finds the first balanced {...} that parses as a JSON object. Returns it with its range. */
    internal fun extractJsonObject(text: String): Pair<JsonObject, IntRange>? {
        var start = text.indexOf('{')
        while (start >= 0) {
            var depth = 0
            var inString = false
            var escaped = false
            for (i in start until text.length) {
                val c = text[i]
                if (inString) {
                    when {
                        escaped -> escaped = false
                        c == '\\' -> escaped = true
                        c == '"' -> inString = false
                    }
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            val slice = text.substring(start, i + 1)
                            val obj = try { json.parseToJsonElement(slice) as? JsonObject } catch (_: Exception) { null }
                            if (obj != null) return obj to (start..i)
                            break
                        }
                    }
                }
            }
            start = text.indexOf('{', start + 1)
        }
        return null
    }

    private fun toToolCall(obj: JsonObject, tools: List<ToolDefinition>): AIToolCall? {
        // Accept {"tool":..}, {"name":..}, {"function":..} and {"tool_call":{...}} wrappers.
        (obj["tool_call"] as? JsonObject)?.let { return toToolCall(it, tools) }
        (obj["function"] as? JsonObject)?.let { inner ->
            if (inner["name"] != null) return toToolCall(inner, tools)
        }
        val name = listOf("tool", "name", "function")
            .firstNotNullOfOrNull { (obj[it] as? JsonPrimitive)?.contentOrNull }
            ?: return null
        val def = tools.firstOrNull { it.name == name } ?: return null

        val argsEl = obj["arguments"] ?: obj["parameters"] ?: obj["args"]
        val argsObj: JsonObject = when (argsEl) {
            is JsonObject -> argsEl
            is JsonPrimitive -> try { json.parseToJsonElement(argsEl.content) as? JsonObject } catch (_: Exception) { null } ?: JsonObject(emptyMap())
            else -> JsonObject(emptyMap())
        }
        val args = argsObj.entries.associate { (k, v) ->
            val param = def.params.firstOrNull { it.name == k }
            k to coerce(v, param?.type)
        }.filterValues { it != null }
        return AIToolCall(id = UUID.randomUUID().toString(), name = name, arguments = args)
    }

    /** Converts JSON to the Kotlin types ToolExecutor expects (Number for ints, String, Boolean). */
    internal fun coerce(el: JsonElement, type: ParamType?): Any? = when (el) {
        is JsonNull -> null
        is JsonPrimitive -> when (type) {
            ParamType.IntType -> el.longOrNull ?: el.doubleOrNull?.toLong()
                ?: el.contentOrNull?.trim()?.toLongOrNull()
            ParamType.BoolType -> el.booleanOrNull ?: when (el.contentOrNull?.trim()?.lowercase()) {
                "sí", "si", "true", "1" -> true
                "no", "false", "0" -> false
                else -> null
            }
            ParamType.StringType -> el.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
            null -> if (el.isString) el.content else el.longOrNull ?: el.booleanOrNull ?: el.content
        }
        is JsonObject -> el.entries.associate { (k, v) -> k to coerce(v, null) }
        is JsonArray -> el.map { coerce(it, null) }
    }

    /** Serialises tool arguments as JSON for the conversation history. */
    fun argsToJson(args: Map<String, Any?>): String = JsonObject(args.mapValues { (_, v) -> anyToJson(v) }).toString()

    private fun anyToJson(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is Number -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to anyToJson(x) })
        is List<*> -> JsonArray(v.map { anyToJson(it) })
        else -> JsonPrimitive(v.toString())
    }
}
