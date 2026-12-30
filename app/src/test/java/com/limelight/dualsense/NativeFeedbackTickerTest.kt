package com.limelight.dualsense

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Fake-clock tests for the native feedback policy ticker extracted from Game. They cover the
 * request/ACK handshake, ACK invalidation on desired-state changes, bounded retry after failed
 * sends, ACK TTL refresh, teardown/reconnect generation guards and the auto-mode recovery window.
 */
class NativeFeedbackTickerTest {
    private class FakeSender(var result: Int = 1) : NativeFeedbackTicker.Sender {
        val calls = ArrayList<Pair<Boolean, Int>>()
        var duringSend: (() -> Unit)? = null
        override fun send(enabled: Boolean, requestId: Int): Int {
            calls += enabled to requestId
            duringSend?.invoke()
            return result
        }
    }

    private class FakeGate : NativeFeedbackTicker.NetworkGate {
        val states = ArrayList<Boolean>()
        override fun setNetworkAllowed(allowed: Boolean) {
            states += allowed
        }
        fun last(): Boolean = states.last()
    }

    private val sender = FakeSender()
    private val gate = FakeGate()
    private val ticker = NativeFeedbackTicker(sender, gate)

    private fun tick(
        now: Long,
        mode: String = "auto",
        native: Boolean = true,
        route: Boolean = true,
        kbps: Int = 50000,
        poor: Boolean = false,
        rtt: Int = 10
    ): Boolean = ticker.tick(ticker.generation(), true, now, mode, native, route, kbps, poor, rtt)

    private fun advance(from: Long, to: Long, mode: String = "auto", step: Long = 500) {
        var t = from
        while (t <= to) {
            tick(t, mode)
            t += step
        }
    }

    @Test
    fun autoModeWaitsForRecoveryThenAdmitsOnlyAfterFreshAck() {
        ticker.onConnected()
        advance(500, 20000)
        // 2 s renewals of the paused state, starting at t = 2000.
        assertEquals((1..10).map { false to it }, sender.calls)
        assertFalse(ticker.isRequested)
        assertFalse(gate.last())

        // 500 ms tick where the 20 s recovery window completes: request id 11 enables traffic.
        assertTrue(tick(22000))
        assertEquals(true to 11, sender.calls.last())
        assertEquals(11, ticker.requestId())
        assertTrue(ticker.isRequested)
        assertFalse("Admission must wait for the ACK of the new request", gate.last())
        assertTrue(ticker.isWaitingForHostAck(22000))

        // ACK for the previous (disabled) request must not admit the enabled request.
        ticker.onAck(10, true, 22100)
        assertFalse(ticker.isAckEnabled)
        tick(22500)
        assertFalse(gate.last())
        assertTrue(ticker.isWaitingForHostAck(22500))

        ticker.onAck(11, true, 22600)
        assertTrue(ticker.isAckEnabled)
        assertTrue(tick(23000))
        assertTrue(gate.last())
        assertFalse(ticker.isWaitingForHostAck(23000))

        // Same-state renewals (12, 13, 14) keep the existing admission while ACK is fresh.
        advance(23500, 28000)
        assertEquals(true to 14, sender.calls.last())
        assertTrue(gate.last())

        // ACK TTL: the ACK from t = 22600 is still valid at +5999 ms and expires at +6000 ms.
        tick(28500)
        assertTrue(gate.last())
        tick(28600)
        assertFalse(gate.last())
        assertTrue(ticker.isWaitingForHostAck(28600))

        // A late ACK for the old request id is ignored; a fresh one for id 14 re-admits.
        ticker.onAck(13, true, 28700)
        tick(29000)
        assertFalse(gate.last())
        ticker.onAck(14, true, 28700)
        tick(29000)
        assertTrue(gate.last())
    }

    @Test
    fun stateChangeRevokesAdmissionAndFailedSendRetriesSameId() {
        ticker.onConnected()
        tick(500, mode = "always")
        assertEquals(true to 1, sender.calls.last())
        ticker.onAck(1, true, 600)
        tick(1000, mode = "always")
        assertTrue(gate.last())

        // Turning feedback off invalidates the enabled ACK immediately, even though the send
        // cannot happen yet (the 2 s retry gate from the last successful send is still closed).
        assertTrue(tick(1500, mode = "off"))
        assertFalse(ticker.isAckEnabled)
        assertFalse(gate.last())
        assertTrue(ticker.isRequested)
        assertEquals(1, ticker.requestId())
        assertTrue(ticker.isWaitingForHostAck(1500))

        // The first send attempt for the new state fails: state, id and last-send are unchanged.
        sender.result = 0
        tick(2500, mode = "off")
        assertEquals(false to 2, sender.calls.last())
        assertTrue(ticker.isRequested)
        assertEquals(1, ticker.requestId())
        assertFalse(gate.last())
        assertEquals("Off", ticker.reason())

        // Bounded 2 s backoff: no new attempt before t = 4500.
        val callsAfterFailure = sender.calls.size
        tick(3000, mode = "off")
        tick(4499, mode = "off")
        assertEquals(callsAfterFailure, sender.calls.size)

        // Retry reuses the same candidate id and only then advances the requested state.
        sender.result = 1
        tick(4500, mode = "off")
        assertEquals(false to 2, sender.calls.last())
        assertFalse(ticker.isRequested)
        assertEquals(2, ticker.requestId())
        assertFalse(gate.last())

        // Same-state renewals continue from the accepted send.
        tick(6500, mode = "off")
        assertEquals(listOf(true to 1, false to 2, false to 2, false to 3), sender.calls)
    }

    @Test
    fun failedSendDoesNotAdvanceStateAndRetriesAfterTwoSeconds() {
        ticker.onConnected()
        sender.result = 0
        tick(1000, mode = "always")
        assertEquals(listOf(true to 1), sender.calls)
        assertFalse(ticker.isRequested)
        assertEquals(0, ticker.requestId())
        assertFalse(ticker.isAckEnabled)
        assertFalse(gate.last())

        // Retry gate is t = 3000; ticks before it must not call the sender again.
        tick(1500, mode = "always")
        tick(2999, mode = "always")
        assertEquals(1, sender.calls.size)

        sender.result = 1
        assertTrue(tick(3000, mode = "always"))
        assertEquals(listOf(true to 1, true to 1), sender.calls)
        assertTrue(ticker.isRequested)
        assertEquals(1, ticker.requestId())
        assertFalse("No ACK yet for the accepted request", gate.last())

        tick(3500, mode = "always")
        assertFalse(gate.last())
        ticker.onAck(1, true, 3500)
        tick(3500, mode = "always")
        assertTrue(gate.last())

        // Renewal at t = 5000 advances the id but keeps the admitted state until the ACK TTL.
        tick(5000, mode = "always")
        assertEquals(listOf(true to 1, true to 1, true to 2), sender.calls)
        assertEquals(2, ticker.requestId())
        assertTrue(ticker.isAckEnabled)
        assertTrue(gate.last())
    }

    @Test
    fun staleAndDisabledAcksAreNotAdmitted() {
        ticker.onConnected()
        tick(1000, mode = "always")
        assertEquals(true to 1, sender.calls.last())

        ticker.onAck(0, true, 1000)
        assertFalse(ticker.isAckEnabled)
        tick(1000, mode = "always")
        assertFalse(gate.last())

        ticker.onAck(1, false, 1200)
        assertFalse(ticker.isAckEnabled)
        tick(1300, mode = "always")
        assertFalse(gate.last())
        assertFalse("A host response answered the request even though it declined", ticker.isWaitingForHostAck(1300))

        ticker.onAck(1, true, 2000)
        tick(2000, mode = "always")
        assertTrue(gate.last())

        // Same-state renewal at t = 3000 keeps admission; ACK TTL expires at t = 8000.
        tick(3000, mode = "always")
        assertEquals(true to 2, sender.calls.last())
        assertTrue(ticker.isAckEnabled)
        assertTrue(gate.last())
        tick(8000, mode = "always")
        assertEquals(true to 3, sender.calls.last())
        assertFalse(gate.last())
        assertTrue(ticker.isWaitingForHostAck(8000))

        // Stale id 2 is ignored; the current id 3 re-admits.
        ticker.onAck(2, true, 8100)
        tick(8100, mode = "always")
        assertFalse(gate.last())
        ticker.onAck(3, true, 8100)
        tick(8100, mode = "always")
        assertTrue(gate.last())
    }

    @Test
    fun suspendDuringSendRejectsInFlightTickAndReconnectStartsFresh() {
        ticker.onConnected()
        sender.duringSend = { ticker.suspend() }
        val observed = ticker.generation()

        // The send lands in the native layer, then teardown happens before the post-send check.
        assertFalse(tick(1000, mode = "always"))
        assertEquals(listOf(true to 1), sender.calls)
        assertEquals(listOf(false), gate.states)
        assertTrue(ticker.isSuspended)
        assertEquals(observed + 1, ticker.generation())

        // A queued tick carrying the pre-teardown generation must do nothing at all.
        sender.duringSend = null
        val stale = observed
        assertFalse(ticker.tick(stale, true, 1500, "always", true, true, 50000, false, 10))
        assertEquals(1, sender.calls.size)
        assertEquals(listOf(false), gate.states)
        // Even a tick using the current generation is rejected while suspended.
        assertFalse(ticker.tick(ticker.generation(), true, 1500, "always", true, true, 50000, false, 10))
        assertEquals(1, sender.calls.size)

        // Reconnect: generation bumps again, the old ACK stays invalid and the new request is
        // sent with the next id (the requested state itself is kept across sessions).
        ticker.onConnected()
        assertFalse(ticker.isSuspended)
        assertEquals(observed + 2, ticker.generation())
        assertFalse(ticker.isAckEnabled)

        // A queued tick from just before the reconnect is also rejected.
        assertFalse(ticker.tick(ticker.generation() - 1, true, 2000, "always", true, true, 50000, false, 10))
        assertEquals(1, sender.calls.size)

        assertTrue(tick(2000, mode = "always"))
        assertEquals(listOf(true to 1, true to 2), sender.calls)
        assertFalse(gate.last())
        ticker.onAck(2, true, 2100)
        tick(2500, mode = "always")
        assertTrue(gate.last())
    }

    @Test
    fun reconnectRequiresFreshRecoveryWindowAndFreshAck() {
        ticker.onConnected()
        advance(500, 20000)
        tick(22000)
        assertEquals(true to 11, sender.calls.last())
        ticker.onAck(11, true, 22100)
        tick(22500)
        assertTrue(gate.last())

        // Reconnect: auto mode starts a brand new 20 s recovery window and re-sends the paused
        // state with a new id; the old enabled ACK must not leak into the new session.
        ticker.onConnected()
        assertFalse(ticker.isAckEnabled)
        tick(23000)
        assertEquals(false to 12, sender.calls.last())
        assertFalse(ticker.isRequested)
        assertFalse(gate.last())

        // Recovery window completes at t = 43000 (23000 + 20000); the 2 s renewal at the same
        // instant carries the enabled request.
        advance(23500, 43000)
        assertEquals(true to 22, sender.calls.last())
        assertTrue(ticker.isRequested)
        assertFalse("Old ACK from the previous session must not admit the new request", gate.last())
        assertTrue(ticker.isWaitingForHostAck(43000))
        assertEquals("Automatic: native PCM enabled", ticker.reason())

        ticker.onAck(22, true, 43100)
        tick(43500)
        assertTrue(gate.last())
    }

    @Test
    fun disconnectedTickDoesNotSendOrTouchTheGate() {
        ticker.onConnected()
        assertFalse(ticker.tick(ticker.generation(), false, 1000, "always", true, true, 50000, false, 10))
        assertTrue(sender.calls.isEmpty())
        assertTrue(gate.states.isEmpty())
    }

    @Test
    fun ackFromControlStreamThreadIsVisibleToMainThreadTick() {
        // Game.setAdaptiveTriggers() -> ticker.onAck() runs on moonlight's control-stream
        // callback thread, while tick() runs on the activity's main-thread timer handler.
        // The ACK written there must be visible to the next tick (volatile fields), otherwise
        // the network gate would stay closed and native feedback traffic never admitted.
        val controlThread = Executors.newSingleThreadExecutor()
        try {
            ticker.onConnected()
            tick(1000, mode = "always")
            assertEquals(true to 1, sender.calls.last())
            assertFalse("Admission must wait for the ACK", gate.last())

            controlThread.submit { ticker.onAck(1, true, 1100) }.get(5, TimeUnit.SECONDS)

            assertTrue("ACK from the control thread must be visible", ticker.isAckEnabled)
            tick(1500, mode = "always")
            assertTrue("The next main-thread tick must admit traffic", gate.last())
            assertFalse(ticker.isWaitingForHostAck(1500))
        } finally {
            controlThread.shutdownNow()
        }
    }

    @Test
    fun ackFromControlStreamThreadForStaleRequestIsIgnored() {
        val controlThread = Executors.newSingleThreadExecutor()
        try {
            ticker.onConnected()
            tick(1000, mode = "always")
            assertEquals(1, ticker.requestId())

            controlThread.submit { ticker.onAck(0, true, 1100) }.get(5, TimeUnit.SECONDS)

            assertFalse(ticker.isAckEnabled)
            tick(1500, mode = "always")
            assertFalse(gate.last())
        } finally {
            controlThread.shutdownNow()
        }
    }
}
