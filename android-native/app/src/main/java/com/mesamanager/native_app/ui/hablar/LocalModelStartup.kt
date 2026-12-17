package com.mesamanager.native_app.ui.hablar

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Independent of provider selection so a fallback cannot hide a local startup failure. */
internal class LocalModelStartup {
    private val message = MutableStateFlow<String?>(null)
    val notice = message.asStateFlow()

    fun reset() { message.value = null }

    suspend fun start(fileReady: Boolean, warmUp: suspend () -> Boolean): Boolean {
        currentCoroutineContext().ensureActive()
        if (!fileReady) {
            reset()
            return false
        }
        val started = try {
            warmUp()
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkageError) {
            false
        } catch (_: Exception) {
            false
        }
        currentCoroutineContext().ensureActive()
        message.value = if (started) null else
            "El archivo está disponible, pero el modelo local no pudo iniciarse."
        return started
    }
}
