package com.mesamanager.native_app.ui.hablar

import android.speech.SpeechRecognizer
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

internal class VoiceWork(parent: Job?, private val release: () -> Unit) {
    val job = SupervisorJob(parent)

    fun stop() {
        job.cancel()
        release()
    }
}

/** Main-thread owner. Resume grants eligibility only, never starts capture. */
internal class VoiceSession(private val stopWork: () -> Unit) {
    private var resumed = false
    private var capture: Any? = null
    var closeCapture: (() -> Unit)? = null

    fun onEvent(event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_RESUME -> resumed = true
            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> pause()
            else -> Unit
        }
    }

    fun begin(): Any? {
        if (!resumed || capture != null) return null
        return Any().also { capture = it }
    }

    fun accepts(token: Any) = resumed && capture === token

    fun finishCapture(token: Any): Boolean {
        if (!accepts(token)) return false
        capture = null
        closeCapture?.invoke()
        closeCapture = null
        return true
    }

    fun stop() {
        capture = null
        closeCapture?.invoke()
        closeCapture = null
        stopWork()
    }

    fun pause() {
        resumed = false
        stop()
    }
}

/**
 * Closes one recognizer without losing the cancel on the service side.
 *
 * cancel() is delivered asynchronously. Unbinding before the service has
 * handled it lets onDestroy clear the session first. The cancel is then
 * dropped ("no preceding startListening") with the microphone still open.
 *
 * So the recognizer stays bound until the service proves it handled the
 * cancel. stopListening() goes out right behind cancel() as a barrier: the
 * service handles both in order, and once the cancel has cleared the session
 * it answers the stop with ERROR_CLIENT. Only that reply unbinds.
 *
 * A slow or frozen service keeps both requests queued. They are re-sent every
 * [RETRY_MS] while bound, so a late answer still releases the microphone and
 * then unbinds. Only after [DEADLINE_MS] with no answer at all is the
 * recognizer destroyed anyway. Nothing here blocks: every call is one-way.
 */
internal class RecognitionClose(
    private val cancel: () -> Unit,
    private val barrier: () -> Unit,
    private val destroy: () -> Unit,
    private val schedule: (Long, () -> Unit) -> Unit,
) {
    private var closed = false
    private var disposed = false
    private var attempts = 0

    val isClosed get() = closed
    val isDisposed get() = disposed

    fun close() {
        if (closed) return
        closed = true
        attempt()
    }

    private fun attempt() {
        if (disposed) return
        if (attempts * RETRY_MS >= DEADLINE_MS) return dispose()
        attempts++
        val sent = runCatching { cancel() }.isSuccess && runCatching { barrier() }.isSuccess
        if (!sent) return dispose()
        schedule(RETRY_MS, ::attempt)
    }

    /** Returns true when the callback belongs to the closing recognizer and must be ignored. */
    fun onError(error: Int): Boolean {
        if (!closed) return false
        if (error == SpeechRecognizer.ERROR_CLIENT) dispose()
        return true
    }

    private fun dispose() {
        if (disposed) return
        disposed = true
        runCatching { destroy() }
    }

    companion object {
        const val RETRY_MS = 2_000L
        const val DEADLINE_MS = 60_000L
    }
}

/**
 * Runs every call to one engine (TextToSpeech) on its own thread. A hung engine
 * blocks only that thread: closing never waits, and later posts become no-ops.
 */
internal class EngineThread<T : Any>(name: String) {
    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, name).apply { isDaemon = true }
    }
    @Volatile private var engine: T? = null

    fun attach(value: T) { engine = value }

    fun post(block: (T) -> Unit): Boolean {
        val target = engine ?: return false
        return runCatching { executor.execute { if (engine === target) runCatching { block(target) } } }.isSuccess
    }

    fun close(last: (T) -> Unit) {
        val target = engine
        engine = null
        if (target != null) runCatching { executor.execute { runCatching { last(target) } } }
        executor.shutdown()
    }
}
