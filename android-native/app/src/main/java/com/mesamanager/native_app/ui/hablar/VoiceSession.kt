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
 * cancel() is delivered asynchronously. Unbinding right after it can destroy
 * the RecognitionService before it handles the queued cancel, and the service
 * then drops it ("no preceding startListening") with the microphone still open.
 * Waiting a fixed time only makes that less likely.
 *
 * Instead, stopListening() goes out right behind cancel() as a barrier. The
 * service handles both in order on one handler. After the cancel has cleared
 * the session, the stop is answered with ERROR_CLIENT. That reply proves the
 * cancel was handled, so only then do we unbind. If the service never answers,
 * we still unbind after [FALLBACK_MS].
 */
internal class RecognitionClose(
    private val cancel: () -> Unit,
    private val barrier: () -> Unit,
    private val destroy: () -> Unit,
    private val schedule: (Long, () -> Unit) -> Unit,
) {
    private var closed = false
    private var disposed = false

    val isClosed get() = closed

    fun close() {
        if (closed) return
        closed = true
        val sent = runCatching { cancel() }.isSuccess && runCatching { barrier() }.isSuccess
        if (sent) schedule(FALLBACK_MS, ::dispose) else dispose()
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
        const val FALLBACK_MS = 3_000L
    }
}
