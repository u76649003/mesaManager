package com.mesamanager.native_app.ui

import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.logging.LogLevel
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SupersededLoadTest {

    // Reproduces QA's intermittent banner: a superseded load cancelled while the
    // body is still arriving fails with a non-cancellation exception.
    @Test fun cancelBeforeHeaders() = cancelledRead(headersFirst = false)

    @Test fun cancelMidBody() = cancelledRead(headersFirst = true)

    private fun cancelledRead(headersFirst: Boolean) = runBlocking {
        val bodyStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Minimal HTTP/1.1 stub: headers and the first byte, then stall.
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            server.accept().use { socket ->
                val input = socket.getInputStream().bufferedReader()
                while (input.readLine().orEmpty().isNotEmpty()) Unit
                val body = "[{\"id\":\"r\"}]".toByteArray()
                val out = socket.getOutputStream()
                val head = ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                    "Content-Length: ${body.size}\r\n\r\n").toByteArray()
                if (headersFirst) {
                    out.write(head)
                    out.write(body, 0, 1)
                    out.flush()
                }
                bodyStarted.countDown()
                release.await(5, TimeUnit.SECONDS)
                runCatching {
                    if (!headersFirst) out.write(head + body.copyOfRange(0, 1))
                    out.write(body, 1, body.size - 1)
                    out.flush()
                }
            }
        }
        try {
            val client = createSupabaseClient("http://127.0.0.1:${server.localPort}", "anon") {
                defaultLogLevel = LogLevel.NONE
                install(Postgrest)
            }
            val failure = CompletableDeferred<Throwable?>()
            val job = launch(Dispatchers.IO) {
                try {
                    client.postgrest["rooms"].select().decodeList<JsonObject>()
                    failure.complete(null)
                } catch (e: Throwable) {
                    failure.complete(e)
                    throw e
                }
            }
            assertTrue(bodyStarted.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            val error = withTimeout(5_000) { failure.await() }
            println("headersFirst=$headersFirst failed with $error caused by ${error?.cause}")
            assertNotNull(error)
        } finally {
            server.close()
        }
    }

    @Test fun supersededLoadDoesNotReport() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var reported = 0
        val job = launch(Dispatchers.Default) {
            reportFailure({ reported++ }) {
                withContext(NonCancellable) { gate.await() }
                throw IOException("closed by cancellation")
            }
        }
        job.cancel()
        gate.complete(Unit)
        job.join()
        assertEquals(0, reported)
    }

    @Test fun activeLoadReportsRealFailure() = runBlocking {
        var reported = 0
        launch { reportFailure({ reported++ }) { throw IOException("HTTP 500") } }.join()
        assertEquals(1, reported)
    }

    @Test fun cancellationIsRethrown() = runBlocking {
        var reported = 0
        val job = launch {
            reportFailure({ reported++ }) { throw CancellationException("superseded") }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(0, reported)
    }
}
