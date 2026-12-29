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
        val pending = ArrayDeque<() -> Unit>()
        var delay = -1L
        val close = RecognitionClose({ calls += "cancel" }, { calls += "stop" }, { calls += "destroy" }) { d, task ->
            delay = d
            pending += task
        }
        fun tick() = pending.removeFirst()()
    }

    @Test fun unbindWaitsForTheServiceToAnswerTheBarrierBehindCancel() {
        val r = Recorder()
        r.close.close()
        assertEquals(listOf("cancel", "stop"), r.calls)
        assertEquals(RecognitionClose.RETRY_MS, r.delay)
        // Callbacks the provider sent before handling the cancel are swallowed and do not unbind.
        assertTrue(r.close.onError(android.speech.SpeechRecognizer.ERROR_NO_MATCH))
        assertEquals(listOf("cancel", "stop"), r.calls)
        // ERROR_CLIENT answers the stop only once the cancel has cleared the session.
        assertTrue(r.close.onError(errorClient))
        assertEquals(listOf("cancel", "stop", "destroy"), r.calls)
        r.tick() // a retry already scheduled does nothing once disposed
        r.close.close()
        assertTrue(r.close.onError(errorClient))
        assertEquals(listOf("cancel", "stop", "destroy"), r.calls)
    }

    @Test fun slowServiceKeepsTheRecognizerBoundAndALateAnswerReleasesIt() {
        val r = Recorder()
        r.close.close()
        // Frozen service: well past the old 3 s fallback, nothing is unbound and the
        // cancel and barrier are re-sent.
        repeat(5) { r.tick() }
        assertFalse(r.close.isDisposed)
        assertFalse("destroy" in r.calls)
        assertEquals(6, r.calls.count { it == "cancel" })
        assertEquals(6, r.calls.count { it == "stop" })
        // The service thaws and answers: only now is it unbound, once.
        assertTrue(r.close.onError(errorClient))
        assertTrue(r.close.onError(errorClient))
        assertEquals(1, r.calls.count { it == "destroy" })
        assertEquals("destroy", r.calls.last())
    }

    @Test fun serviceThatNeverAnswersIsUnboundOnlyAfterTheLongDeadline() {
        val r = Recorder()
        r.close.close()
        var elapsed = 0L
        while (!r.close.isDisposed) {
            r.tick()
            elapsed += RecognitionClose.RETRY_MS
        }
        assertEquals(RecognitionClose.DEADLINE_MS, elapsed)
        assertTrue(elapsed >= 30_000L)
        assertEquals("destroy", r.calls.last())
        assertEquals(1, r.calls.count { it == "destroy" })
        assertTrue(r.pending.isEmpty())
    }

    @Test fun closingAHungEngineNeverBlocksTheCaller() {
        val hang = java.util.concurrent.CountDownLatch(1)
        val stopped = java.util.concurrent.CountDownLatch(1)
        val engine = EngineThread<StringBuilder>("test-tts")
        val log = StringBuilder()
        engine.attach(log)
        // The engine is stuck inside a speak call.
        val entered = java.util.concurrent.CountDownLatch(1)
        assertTrue(engine.post { entered.countDown(); hang.await() })
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val started = System.nanoTime()
        engine.close { stopped.countDown() }
        assertFalse(engine.post { it.append("late") })
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("close took $tookMs ms", tookMs < 200)
        assertEquals(1L, stopped.count) // stop/shutdown still queued behind the hung call
        hang.countDown()
        assertTrue(stopped.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("", log.toString())
    }

    @Test fun pauseWithAHungEngineReturnsAtOnce() {
        val hang = java.util.concurrent.CountDownLatch(1)
        val engine = EngineThread<Any>("test-tts")
        engine.attach(Any())
        engine.post { hang.await() }
        val session = VoiceSession { engine.close { hang.await() } }
        session.onEvent(Event.ON_RESUME)
        session.begin()
        val started = System.nanoTime()
        session.onEvent(Event.ON_PAUSE)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 200)
        hang.countDown()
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
