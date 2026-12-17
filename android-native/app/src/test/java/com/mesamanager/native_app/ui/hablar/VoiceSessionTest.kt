package com.mesamanager.native_app.ui.hablar

import androidx.lifecycle.Lifecycle.Event
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class VoiceSessionTest {
    @Test fun homeDuringListeningInferenceAndSpeech() = interrupt(Event.ON_PAUSE, Event.ON_STOP)
    @Test fun lockDuringListeningInferenceAndSpeech() = interrupt(Event.ON_PAUSE)
    @Test fun stopWithoutPause() = interrupt(Event.ON_STOP)

    private fun interrupt(vararg events: Event) {
        for (phase in listOf(VoiceMode.LISTENING, VoiceMode.PROCESSING, VoiceMode.SPEAKING)) {
            var releases = 0
            var closes = 0
            var work: VoiceWork? = VoiceWork(null) { releases++ }
            val warmUp = Job(work!!.job)
            val session = VoiceSession {
                work?.stop()
                work = null
            }
            assertNull(session.begin())
            session.onEvent(Event.ON_RESUME)
            val old = session.begin()!!
            session.closeCapture = {
                assertFalse(session.accepts(old))
                closes++
            }
            assertNull(session.begin())
            if (phase != VoiceMode.LISTENING) assertTrue(session.finishCapture(old))
            val inference = if (phase == VoiceMode.PROCESSING) Job(work!!.job) else null
            val speech = if (phase == VoiceMode.SPEAKING) Job(work!!.job) else null
            events.forEach(session::onEvent)
            assertTrue(warmUp.isCancelled)
            inference?.let { assertTrue(it.isCancelled) }
            speech?.let { assertTrue(it.isCancelled) }
            assertNull(session.begin())
            session.onEvent(Event.ON_RESUME)
            assertEquals(1, closes)
            assertEquals(1, releases)
            assertFalse(session.finishCapture(old))
            val next = session.begin()!!
            assertFalse(session.finishCapture(old))
            assertTrue(session.accepts(next))
            session.pause() // disposal
            assertFalse(session.accepts(next))
        }
    }
}
