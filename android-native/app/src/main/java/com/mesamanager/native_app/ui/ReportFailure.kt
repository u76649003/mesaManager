package com.mesamanager.native_app.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Runs [block] and calls [onFailure] for real errors only.
 *
 * A load cancelled while its response body is still being read fails with an
 * I/O error that supabase-kt wraps in HttpRequestException, not with a
 * CancellationException. If the caller is no longer active the failure belongs
 * to a superseded request, so cancellation is rethrown instead of reported.
 */
internal suspend inline fun reportFailure(onFailure: () -> Unit, block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        onFailure()
    }
}
