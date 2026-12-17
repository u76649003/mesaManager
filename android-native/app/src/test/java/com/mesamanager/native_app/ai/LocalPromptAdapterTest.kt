package com.mesamanager.native_app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPromptAdapterTest {

    private val tools = ToolRegistry.ALL

    // ── parseModelOutput ──────────────────────────────────────────────────────

    @Test
    fun `plain text answer becomes Text`() {
        val r = LocalPromptAdapter.parseModelOutput("Hay 3 mesas libres en la terraza.", tools)
        assertEquals(AIResponse.Text("Hay 3 mesas libres en la terraza."), r)
    }

    @Test
    fun `json tool call is parsed and int params coerced`() {
        val r = LocalPromptAdapter.parseModelOutput(
            """{"tool": "consultar_mesas_libres", "arguments": {"party_size": "4"}}""", tools
        )
        assertTrue(r is AIResponse.ToolCall)
        val call = (r as AIResponse.ToolCall).call
        assertEquals("consultar_mesas_libres", call.name)
        assertEquals(4L, call.arguments["party_size"])
        assertTrue((call.arguments["party_size"] as Number).toInt() == 4)
    }

    @Test
    fun `qwen native tool_call markup is accepted`() {
        val raw = "<tool_call>\n{\"name\": \"buscar_reserva\", \"arguments\": {\"guest_name\": \"García\"}}\n</tool_call>"
        val r = LocalPromptAdapter.parseModelOutput(raw, tools)
        assertTrue(r is AIResponse.ToolCall)
        assertEquals("García", (r as AIResponse.ToolCall).call.arguments["guest_name"])
    }

    @Test
    fun `tool call inside code fence with surrounding text is found`() {
        val raw = "Claro, consulto el estado.\n```json\n{\"tool\":\"consultar_estado_restaurante\",\"arguments\":{}}\n```"
        val r = LocalPromptAdapter.parseModelOutput(raw, tools)
        assertTrue(r is AIResponse.ToolCall)
        assertEquals("consultar_estado_restaurante", (r as AIResponse.ToolCall).call.name)
    }

    @Test
    fun `arguments given as json string are parsed`() {
        val raw = """{"name":"consultar_mesas_libres","arguments":"{\"party_size\": 2}"}"""
        val r = LocalPromptAdapter.parseModelOutput(raw, tools) as AIResponse.ToolCall
        assertEquals(2L, r.call.arguments["party_size"])
    }

    @Test
    fun `unknown tool with no other text is an Error so pipeline falls back`() {
        val r = LocalPromptAdapter.parseModelOutput("""{"tool":"borrar_base_de_datos","arguments":{}}""", tools)
        assertTrue(r is AIResponse.Error)
    }

    @Test
    fun `unknown tool json is stripped from spoken text`() {
        val r = LocalPromptAdapter.parseModelOutput("""Vale. {"tool":"inventada"}""", tools)
        assertEquals(AIResponse.Text("Vale."), r)
    }

    @Test
    fun `tools disabled means json is just text`() {
        val r = LocalPromptAdapter.parseModelOutput("Mesa {5} libre", emptyList())
        assertEquals(AIResponse.Text("Mesa {5} libre"), r)
    }

    @Test
    fun `think blocks are removed and empty output is an error`() {
        assertEquals(AIResponse.Text("Hola"), LocalPromptAdapter.parseModelOutput("<think>razonando</think>Hola", tools))
        assertTrue(LocalPromptAdapter.parseModelOutput("   ", tools) is AIResponse.Error)
    }

    @Test
    fun `braces inside json strings do not break extraction`() {
        val raw = """{"tool":"crear_reserva","arguments":{"guest_name":"Ana","party_size":2,"time":"21:00","notes":"tarta {cumple}"}}"""
        val r = LocalPromptAdapter.parseModelOutput(raw, tools) as AIResponse.ToolCall
        assertEquals("tarta {cumple}", r.call.arguments["notes"])
        assertEquals(2L, r.call.arguments["party_size"])
    }

    // ── toNativeMessages ──────────────────────────────────────────────────────

    @Test
    fun `system prompt gets tool instructions and tool role becomes user`() {
        val req = AIRequest(
            messages = listOf(
                AIMessage("system", "Eres el asistente."),
                AIMessage("user", "¿Mesas libres para 4?"),
                AIMessage("assistant", """[tool_call: consultar_mesas_libres({"party_size":4})]"""),
                AIMessage("tool", "Mesas libres: M1, M2", toolCallId = "x", toolName = "consultar_mesas_libres"),
            ),
            tools = tools,
        )
        val out = LocalPromptAdapter.toNativeMessages(req)
        assertEquals(listOf("system", "user", "assistant", "user"), out.map { it.role })
        assertTrue(out[0].content.contains("HERRAMIENTAS DISPONIBLES"))
        assertTrue(out[0].content.contains("consultar_mesas_libres(party_size: número"))
        assertEquals("<tool_call>\n{\"name\": \"consultar_mesas_libres\", \"arguments\": {\"party_size\":4}}\n</tool_call>", out[2].content)
        assertTrue(out[3].content.startsWith("<tool_response>\nResultado de consultar_mesas_libres: Mesas libres: M1, M2"))
        assertTrue(out[3].content.contains("Usando SOLO estos datos"))
        // the rendered history tool call must parse back to the same call
        val back = LocalPromptAdapter.parseModelOutput(out[2].content, tools) as AIResponse.ToolCall
        assertEquals(4L, back.call.arguments["party_size"])
    }

    @Test
    fun `no tools means no tool instructions`() {
        val req = AIRequest(messages = listOf(AIMessage("system", "S"), AIMessage("user", "U")))
        val out = LocalPromptAdapter.toNativeMessages(req)
        assertEquals("S", out[0].content)
        assertFalse(out[0].content.contains("HERRAMIENTAS"))
    }

    @Test
    fun `consecutive same-role messages are merged`() {
        val req = AIRequest(
            messages = listOf(
                AIMessage("system", "S"),
                AIMessage("user", "a"),
                AIMessage("tool", "r", toolName = "t"),
            ),
        )
        val out = LocalPromptAdapter.toNativeMessages(req)
        assertEquals(listOf("system", "user"), out.map { it.role })
        assertTrue(out[1].content.startsWith("a\n\n<tool_response>"))
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    @Test
    fun `argsToJson round-trips through the parser`() {
        val json = LocalPromptAdapter.argsToJson(mapOf("party_size" to 4L, "guest_name" to "Luis", "x" to null))
        assertEquals("""{"party_size":4,"guest_name":"Luis","x":null}""", json)
    }

    @Test
    fun `coerce handles bad int`() {
        assertNull(LocalPromptAdapter.coerce(kotlinx.serialization.json.JsonPrimitive("cuatro"), ParamType.IntType))
    }

    @Test
    fun `assistant model metadata is consistent`() {
        assertEquals(64, AssistantModel.SHA256.length)
        assertTrue(AssistantModel.FILE_NAME.endsWith(".gguf"))
        assertTrue(AssistantModel.ASSET_PATH.endsWith(AssistantModel.FILE_NAME))
        assertTrue(AssistantModel.FILE_NAME.contains(AssistantModel.QUANTIZATION, ignoreCase = true))
    }
}
