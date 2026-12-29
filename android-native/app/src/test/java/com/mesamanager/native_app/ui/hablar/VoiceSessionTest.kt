package com.mesamanager.native_app.ui.hablar

import androidx.lifecycle.Lifecycle.Event
import com.mesamanager.native_app.ai.PendingAction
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

    private val errorClient = android.speech.SpeechRecognizer.ERROR_CLIENT

    private class Recorder {
        val calls = mutableListOf<String>()
        var fallback: (() -> Unit)? = null
        var delay = -1L
        val close = RecognitionClose({ calls += "cancel" }, { calls += "stop" }, { calls += "destroy" }) { d, task ->
            delay = d
            fallback = task
        }
    }

    @Test fun unbindWaitsForTheServiceToAnswerTheBarrierBehindCancel() {
        val r = Recorder()
        r.close.close()
        assertEquals(listOf("cancel", "stop"), r.calls)
        // Callbacks the provider sent before handling the cancel are swallowed and do not unbind.
        assertTrue(r.close.onError(android.speech.SpeechRecognizer.ERROR_NO_MATCH))
        assertEquals(listOf("cancel", "stop"), r.calls)
        // ERROR_CLIENT answers the stop only once the cancel has cleared the session.
        assertTrue(r.close.onError(errorClient))
        assertEquals(listOf("cancel", "stop", "destroy"), r.calls)
        r.fallback!!()
        r.close.close()
        assertTrue(r.close.onError(errorClient))
        assertEquals(listOf("cancel", "stop", "destroy"), r.calls)
    }

    @Test fun silentServiceIsStillUnboundAfterTheFallback() {
        val r = Recorder()
        r.close.close()
        assertEquals(RecognitionClose.FALLBACK_MS, r.delay)
        r.fallback!!()
        assertEquals(listOf("cancel", "stop", "destroy"), r.calls)
    }

    @Test fun errorsBeforeCloseBelongToTheCapture() {
        val r = Recorder()
        assertFalse(r.close.onError(errorClient))
        assertTrue(r.calls.isEmpty())
    }

    @Test fun cancellationPrecedesUnbindAndOldCallbacksCannotEndTheNextTurn() {
        val r = Recorder()
        val session = VoiceSession { r.calls += "release" }
        session.onEvent(Event.ON_RESUME)
        val old = session.begin()!!
        session.closeCapture = {
            assertFalse(session.accepts(old))
            r.close.close()
        }
        session.onEvent(Event.ON_PAUSE)
        assertEquals(listOf("cancel", "stop", "release"), r.calls)
        session.onEvent(Event.ON_RESUME)
        val next = session.begin()!!
        assertFalse(session.finishCapture(old))
        r.close.onError(errorClient)
        assertTrue(session.accepts(next))
        assertEquals(listOf("cancel", "stop", "release", "destroy"), r.calls)
    }

    @Test fun cancelOrBarrierFailureStillDestroysAndReleasesWork() {
        for (failCancel in listOf(true, false)) {
            var destroyed = false
            var released = false
            val session = VoiceSession { released = true }
            val close = RecognitionClose(
                { if (failCancel) error("disconnected") },
                { error("disconnected") },
                { destroyed = true },
            ) { _, _ -> fail() }
            session.onEvent(Event.ON_RESUME)
            session.begin()
            session.closeCapture = close::close
            session.pause()
            assertTrue(destroyed && released)
        }
    }

    @Test fun returningFromHomeOrLockCannotConfirmAnOldReservation() {
        for (event in listOf(Event.ON_PAUSE, Event.ON_STOP, Event.ON_DESTROY)) {
            val dialog = VoiceDialog()
            val session = VoiceSession(dialog::clear)
            session.onEvent(Event.ON_RESUME)
            dialog.pendingReservation = PendingReservation("Test", 2, "2030-01-01", "21:00")
            dialog.conversation.updateContext {
                withPendingAction(PendingAction.CancelReservation("test", "Test", "21:00", "cancel"))
            }
            session.onEvent(event)
            session.onEvent(Event.ON_RESUME)
            assertNull(dialog.pendingReservation)
            assertNull(dialog.conversation.context.pendingAction)
        }
    }
}
