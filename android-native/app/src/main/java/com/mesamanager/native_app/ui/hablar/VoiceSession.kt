package com.mesamanager.native_app.ui.hablar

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
 * Android 11 dispatches cancel on the client and service loopers. Unbinding
 * immediately can destroy the service before it handles the queued cancel.
 * Keep only this recognizer bound briefly. Never keep a pending start alive.
 */
internal class RecognitionClose(
    private val cancel: () -> Unit,
    private val destroy: () -> Unit,
    private val schedule: (Long, () -> Unit) -> Unit,
) {
    private var ready = false
    private var closed = false

    fun onReady() { ready = true }

    fun close() {
        if (closed) return
        closed = true
        val sent = runCatching { cancel() }.isSuccess
        fun dispose() {
            runCatching { destroy() }
        }
        if (ready && sent) schedule(750L, ::dispose) else dispose()
    }
}
