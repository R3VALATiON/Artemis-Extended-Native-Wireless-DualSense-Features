package com.limelight.dualsense

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fake-clock tests for the native DualSense PCM ownership and sequence stage (PAD-05).
 * They bind the host's controller index to one route, reject foreign controllers while
 * that owner is live, rebind after owner silence, and preserve the reorder, gap-skip and
 * capture-restart behaviour the bridge previously inlined for one shared stream.
 */
class DualSenseAudioReceiverTest {
    private fun pcm(frames: Int, tag: Int): ByteArray = ByteArray(frames * 8) { tag.toByte() }

    private fun DualSenseAudioReceiver.feed(
        controller: Int,
        sequence: Int,
        now: Long,
        frames: Int = 1,
        tag: Int = sequence and 0xFF,
    ): List<DualSenseAudioReceiver.Packet> =
        offer(controller, sequence, frames, pcm(frames, tag), now)

    private fun List<DualSenseAudioReceiver.Packet>.tags(): List<Int> =
        map { it.pcm[0].toInt() and 0xFF }

    @Test
    fun firstControllerBindsAsOwnerAndDeliversImmediately() {
        val receiver = DualSenseAudioReceiver()
        val out = receiver.feed(controller = 2, sequence = 10, now = 1000, frames = 3, tag = 0xAB)

        assertEquals(2, receiver.ownerController)
        assertEquals(11, receiver.expectedSequence)
        assertEquals(1, out.size)
        assertEquals(3, out[0].frameCount)
        assertArrayEquals(pcm(3, 0xAB), out[0].pcm)
        assertEquals(0L, receiver.foreignPackets)
    }

    @Test
    fun foreignControllerIsRejectedWhileOwnerIsLive() {
        val receiver = DualSenseAudioReceiver()
        assertEquals(listOf(0x10), receiver.feed(0, 100, 1000, tag = 0x10).tags())

        assertTrue(receiver.feed(1, 500, 1010, tag = 0x20).isEmpty())

        assertEquals(0, receiver.ownerController)
        assertEquals(1L, receiver.foreignPackets)
        assertEquals(101, receiver.expectedSequence)
        assertEquals(0L, receiver.packetsOutOfOrder)
        assertEquals(listOf(0x11), receiver.feed(0, 101, 1020, tag = 0x11).tags())
    }

    @Test
    fun foreignTrafficCannotFillOrAdvanceTheOwnerSequenceWindow() {
        val receiver = DualSenseAudioReceiver()
        receiver.feed(0, 0, 1000, tag = 0)

        // A foreign interleaved stream with contiguous sequences must neither fill the
        // owner's reorder window nor be counted as owner loss/reordering.
        for (seq in 1..8) {
            assertTrue(receiver.feed(1, seq, 1000L + seq, tag = seq).isEmpty())
        }

        assertEquals(8L, receiver.foreignPackets)
        assertEquals(0L, receiver.packetsLost)
        assertEquals(0L, receiver.packetsOutOfOrder)
        assertEquals(1, receiver.expectedSequence)
        assertEquals(0, receiver.ownerController)
        assertEquals(listOf(1), receiver.feed(0, 1, 1100).tags())
        assertEquals(2, receiver.expectedSequence)
    }

    @Test
    fun reordersInsideTheWindowWithoutCountingLoss() {
        val receiver = DualSenseAudioReceiver()
        receiver.feed(0, 5, 1000)

        assertTrue(receiver.feed(0, 7, 1003).isEmpty())
        val out = receiver.feed(0, 6, 1002)

        assertEquals(listOf(6, 7), out.tags())
        assertEquals(8, receiver.expectedSequence)
        assertEquals(1L, receiver.packetsOutOfOrder)
        assertEquals(0L, receiver.packetsLost)
    }

    @Test
    fun skipsMissingPacketOnlyAfterTheReorderWindowFills() {
        val receiver = DualSenseAudioReceiver()
        receiver.feed(0, 0, 1000)

        assertTrue(receiver.feed(0, 2, 1001).isEmpty())
        assertTrue(receiver.feed(0, 3, 1002).isEmpty())
        assertTrue(receiver.feed(0, 4, 1003).isEmpty())
        val out = receiver.feed(0, 5, 1004)

        assertEquals(listOf(2, 3, 4, 5), out.tags())
        assertEquals(1L, receiver.packetsLost)
        assertEquals(6, receiver.expectedSequence)
    }

    @Test
    fun acceptsSequenceRestartWithoutTearingDownTheOwner() {
        val receiver = DualSenseAudioReceiver()
        receiver.feed(0, 2000, 1000)
        assertEquals(2001, receiver.expectedSequence)

        // A low sequence arriving after a long run is a capture restart, not a stale packet.
        val out = receiver.feed(0, 2, 1001)

        assertEquals(listOf(2), out.tags())
        assertEquals(0, receiver.ownerController)
        assertEquals(0L, receiver.ownerRebinds)
        assertEquals(3, receiver.expectedSequence)
        assertEquals(0L, receiver.packetsLost)
        assertEquals(0L, receiver.packetsOutOfOrder)
        assertEquals(listOf(3), receiver.feed(0, 3, 1002).tags())
    }

    @Test
    fun dropsDuplicateAndLateOwnerPackets() {
        val receiver = DualSenseAudioReceiver()
        receiver.feed(0, 0, 1000)
        receiver.feed(0, 1, 1001)
        receiver.feed(0, 2, 1002)

        assertTrue(receiver.feed(0, 2, 1003).isEmpty())
        assertTrue(receiver.feed(0, 0, 1004).isEmpty())

        assertEquals(3, receiver.expectedSequence)
        assertEquals(2L, receiver.packetsOutOfOrder)
        assertEquals(0L, receiver.packetsLost)
    }

    @Test
    fun rebindsToNewOwnerOnlyAfterTheOldOwnerIsSilent() {
        val receiver = DualSenseAudioReceiver()
        receiver.feed(0, 100, 1000)

        // 1199 ms of silence: still the live owner's window.
        assertTrue(receiver.feed(1, 7, 2199).isEmpty())
        assertEquals(0, receiver.ownerController)
        assertEquals(1L, receiver.foreignPackets)
        assertEquals(0L, receiver.ownerRebinds)

        // 1200 ms of silence: a new controller can take the route with a fresh window.
        assertEquals(listOf(8), receiver.feed(1, 8, 2200, tag = 8).tags())
        assertEquals(1, receiver.ownerController)
        assertEquals(9, receiver.expectedSequence)
        assertEquals(1L, receiver.ownerRebinds)
        assertEquals(0L, receiver.packetsLost)

        // The old owner is now the foreign stream.
        assertTrue(receiver.feed(0, 101, 2210).isEmpty())
        assertEquals(2L, receiver.foreignPackets)
        assertEquals(9, receiver.expectedSequence)
    }

    @Test
    fun foreignPacketsDoNotResetTheSilenceTimer() {
        val receiver = DualSenseAudioReceiver()
        receiver.feed(0, 0, 1000)
        assertTrue(receiver.feed(1, 0, 1500).isEmpty())
        assertTrue(receiver.feed(0, 1, 2000).any())
        // The owner packet at 2000 refreshed liveness, so 2199 is only 199 ms later.
        assertTrue(receiver.feed(1, 1, 2199).isEmpty())
        assertEquals(0, receiver.ownerController)
        assertEquals(2L, receiver.foreignPackets)
    }

    @Test
    fun resetClearsOwnershipSequenceAndBufferedGap() {
        val receiver = DualSenseAudioReceiver()
        receiver.feed(0, 0, 1000)
        assertTrue(receiver.feed(0, 2, 1001).isEmpty())

        receiver.reset()
        assertEquals(-1, receiver.ownerController)
        assertEquals(-1, receiver.expectedSequence)

        // The next controller starts from its own first sequence without needing silence.
        assertEquals(listOf(42), receiver.feed(1, 42, 1002).tags())
        assertEquals(1, receiver.ownerController)
        assertEquals(43, receiver.expectedSequence)
        assertEquals(0L, receiver.ownerRebinds)
        assertEquals(0L, receiver.packetsLost)
        // Statistics stay cumulative across a reset; the gap buffered before it does not.
        assertEquals(1L, receiver.packetsOutOfOrder)
    }
}
