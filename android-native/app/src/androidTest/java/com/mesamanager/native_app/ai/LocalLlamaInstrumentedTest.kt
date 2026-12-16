package com.mesamanager.native_app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end test of the NDK llama.cpp engine with a real GGUF model, fully offline.
 *
 * Setup (model is NOT bundled in the APK):
 *   adb push qwen2.5-0.5b-instruct-q4_k_m.gguf /data/local/tmp/
 *   ./gradlew -Pllama.abis=x86_64 :app:connectedDebugAndroidTest   (emulator)
 *   ./gradlew :app:connectedDebugAndroidTest                         (arm device)
 *
 * The test copies the model into the app's filesDir/models (same place the
 * in-app downloader writes to) and drives LocalLlamaProvider exactly like
 * HablarViewModel does. Skipped (not failed) when no model was pushed.
 */
@RunWith(AndroidJUnit4::class)
class LocalLlamaInstrumentedTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val spec = LocalModelCatalog.QWEN25_05B
    private lateinit var settings: AISettings
    private lateinit var provider: LocalLlamaProvider

    @Before
    fun setUp() {
        assumeTrue("libllama_jni.so not available for this ABI", LlamaJni.tryLoad())
        val modelsDir = File(ctx.filesDir, "models").apply { mkdirs() }
        val target = File(modelsDir, spec.fileName)
        if (!target.exists()) {
            val pushed = File("/data/local/tmp/${spec.fileName}")
            assumeTrue("Push ${spec.fileName} to /data/local/tmp first", pushed.canRead())
            pushed.copyTo(target)
        }
        settings = AISettings(ctx).apply {
            localModelEnabled = true
            localModelFileName = spec.fileName
            localContextSize = 2048
        }
        provider = LocalLlamaProvider(ctx, settings)
        Log.i(TAG, "systemInfo: ${LlamaJni.systemInfo()}")
    }

    @After
    fun tearDown() {
        if (::provider.isInitialized) runBlocking { provider.unloadModel() }
    }

    @Test
    fun loadsModelAndAnswersOffline(): Unit = runBlocking {
        assertTrue(provider.isAvailable())
        val t0 = System.currentTimeMillis()
        assertTrue("model load failed", provider.loadModel())
        Log.i(TAG, "load ms=${System.currentTimeMillis() - t0} mem=${provider.getMemoryUsageMb()}MB")

        val t1 = System.currentTimeMillis()
        val r = provider.chat(
            AIRequest(
                messages = listOf(
                    AIMessage("system", "Responde en español, en una frase corta."),
                    AIMessage("user", "¿Cuál es la capital de España?"),
                ),
                maxTokens = 32,
                temperature = 0f,
            )
        )
        Log.i(TAG, "chat ms=${System.currentTimeMillis() - t1} -> $r")
        assertTrue("expected Text, got $r", r is AIResponse.Text)
        assertTrue("unexpected answer: $r", (r as AIResponse.Text).content.contains("Madrid", ignoreCase = true))
    }

    @Test
    fun producesToolCallForRestaurantQuery(): Unit = runBlocking {
        assertTrue(provider.loadModel())
        val conversation = ConversationManager().apply {
            startSession()
            addUserMessage("¿Qué mesas libres hay para 4 personas?")
        }
        val t0 = System.currentTimeMillis()
        val r = provider.chat(conversation.buildRequest(tools = ToolRegistry.ALL).copy(temperature = 0f))
        Log.i(TAG, "tool chat ms=${System.currentTimeMillis() - t0} -> $r")
        assertTrue("expected ToolCall, got $r", r is AIResponse.ToolCall)
        val call = (r as AIResponse.ToolCall).call
        assertTrue(
            "unexpected tool ${call.name}",
            call.name in setOf("consultar_mesas_libres", "buscar_mejor_mesa", "consultar_mesas"),
        )

        // Second half of the voice pipeline: feed a (simulated) ToolExecutor result back,
        // exactly as HablarViewModel does, and expect a spoken Spanish answer.
        // The system prompt + tool list prefix is reused from the KV cache, so this is faster.
        conversation.addAssistantToolCall(call.id, call.name, LocalPromptAdapter.argsToJson(call.arguments))
        conversation.addToolResult(call.name, call.id, "Mesas libres para 4: Mesa 3 (terraza, 4 pax), Mesa 7 (salón, 6 pax).")
        val t1 = System.currentTimeMillis()
        val followUp = provider.chat(conversation.buildRequest(tools = ToolRegistry.ALL).copy(temperature = 0f))
        val followMs = System.currentTimeMillis() - t1
        Log.i(TAG, "follow-up ms=$followMs (first call ${t1 - t0} ms) -> $followUp")
        // Structural check: the pipeline must yield a speakable Spanish sentence (not JSON,
        // not another tool call). Answer *quality* depends on model size and is only logged:
        // 0.5B is the test model, 1.5B is recommended for production.
        assertTrue("expected Text answer, got $followUp", followUp is AIResponse.Text)
        val answer = (followUp as AIResponse.Text).content
        assertTrue("answer must not be JSON: $answer", !answer.trimStart().startsWith("{"))
        Log.i(TAG, "follow-up uses tool data: ${answer.contains("3") || answer.contains("7")}")
    }

    @Test
    fun cancelStopsGeneration(): Unit = runBlocking {
        assertTrue(provider.loadModel())
        val thread = Thread { Thread.sleep(300); provider.cancel() }
        thread.start()
        val r = provider.chat(
            AIRequest(
                messages = listOf(AIMessage("user", "Escribe una historia muy larga sobre un restaurante.")),
                maxTokens = 256,
            )
        )
        thread.join()
        assertTrue("expected cancellation error, got $r", r is AIResponse.Error)
        // The handle must still be usable after a cancel.
        val again = provider.chat(AIRequest(messages = listOf(AIMessage("user", "Di hola.")), maxTokens = 8, temperature = 0f))
        assertTrue("engine unusable after cancel: $again", again is AIResponse.Text)
    }

    private companion object { const val TAG = "LocalLlamaTest" }
}
