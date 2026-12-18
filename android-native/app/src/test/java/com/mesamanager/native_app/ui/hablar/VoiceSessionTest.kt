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

    @Test fun rapidExitBeforeConnectionDoesNotLeaveAQueuedStart() {
        val calls = mutableListOf<String>()
        val close = RecognitionClose({ calls += "cancel" }, { calls += "destroy" }) { _, _ ->
            fail("A pending connection must be unbound immediately")
        }
        close.close()
        close.onReady()
        close.close()
        assertEquals(listOf("cancel", "destroy"), calls)
    }

    @Test fun cancellationPrecedesUnbindAndOldCallbacksCannotEndTheNextTurn() {
        val calls = mutableListOf<String>()
        val session = VoiceSession { calls += "release" }
        session.onEvent(Event.ON_RESUME)
        val old = session.begin()!!
        lateinit var dispose: () -> Unit
        val close = RecognitionClose({
            assertFalse(session.accepts(old))
            calls += "cancel"
        }, { calls += "destroy" }) { delay, task ->
            assertEquals(750L, delay)
            dispose = task
        }
        close.onReady()
        session.closeCapture = close::close
        session.onEvent(Event.ON_PAUSE)
        assertEquals(listOf("cancel", "release"), calls)
        session.onEvent(Event.ON_RESUME)
        val next = session.begin()!!
        assertFalse(session.finishCapture(old))
        dispose()
        assertTrue(session.accepts(next))
        assertEquals(listOf("cancel", "release", "destroy"), calls)
    }

    @Test fun cancelFailureStillDestroysAndReleasesWork() {
        var destroyed = false
        var released = false
        val session = VoiceSession { released = true }
        val close = RecognitionClose({ error("disconnected") }, { destroyed = true }) { _, _ -> fail() }
        session.onEvent(Event.ON_RESUME)
        session.begin()
        session.closeCapture = close::close
        close.onReady()
        session.pause()
        assertTrue(destroyed && released)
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
