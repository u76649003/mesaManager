package com.mesamanager.native_app.ui.hablar

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LocalModelStartupTest {
    private val startup = LocalModelStartup()

    @Test fun noAttemptBeforeFileIsReady() = runBlocking {
        var attempted = false
        assertFalse(startup.start(false) { attempted = true; true })
        assertFalse(attempted)
        assertNull(startup.notice.value)
    }

    @Test fun failedInitShowsNoticeUntilSuccess() = runBlocking {
        assertFalse(startup.start(true) { false })
        assertTrue(startup.notice.value!!.contains("no pudo iniciarse"))
        assertTrue(startup.start(true) { true })
        assertNull(startup.notice.value)
    }

    @Test fun nativeLinkFailureIsVisibleUntilSessionCloses() = runBlocking {
        assertFalse(startup.start(true) { throw UnsatisfiedLinkError() })
        assertNotNull(startup.notice.value)
        startup.reset()
        assertNull(startup.notice.value)
    }

    @Test fun stoppingDuringInitDoesNotPublishLateFailure() = runBlocking {
        val session = launch {
            startup.start(true) {
                cancel()
                false
            }
        }
        session.join()
        assertTrue(session.isCancelled)
        assertNull(startup.notice.value)
    }
}
