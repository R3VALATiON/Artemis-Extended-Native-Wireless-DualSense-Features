package com.limelight.dualsense

/**
 * Pure packet ownership, sequence and reorder stage for Apollo Extended's
 * native DualSense four-channel PCM.
 *
 * The host stamps every packet with the player index of the DualSense that
 * owns its capture worker. This stage binds that controller as the owner of
 * the native audio route, keeps one sequence window for the owner only, and
 * rejects packets stamped with another controller while the owner is still
 * live. If the owner stays silent for [ownerRebindSilenceMs], a new controller
 * may take the route over with a fresh sequence window.
 *
 * No Android dependencies: unit tests drive it with a fake clock.
 */
internal class DualSenseAudioReceiver(
    private val reorderWindowPackets: Int = 4,
    private val ownerRebindSilenceMs: Long = 1200,
) {
    class Packet(val frameCount: Int, val pcm: ByteArray)

    /** Controller number that currently owns the native audio route, or -1. */
    var ownerController: Int = -1
        private set

    /** Next sequence number expected from [ownerController], or -1 before the first packet. */
    var expectedSequence: Int = -1
        private set

    var packetsLost: Long = 0
        private set
    var packetsOutOfOrder: Long = 0
        private set
    var foreignPackets: Long = 0
        private set
    var ownerRebinds: Long = 0
        private set

    private var lastOwnerPacketAtMs: Long = 0
    private val pending = HashMap<Int, Packet>()

    /** Drops ownership and buffered state; used when the stream stops or resets. */
    fun reset() {
        ownerController = -1
        expectedSequence = -1
        lastOwnerPacketAtMs = 0
        pending.clear()
    }

    /**
     * Offers one validated four-channel packet and returns the packets that
     * are now ready to play, in sequence order. An empty list means the packet
     * was buffered waiting for a gap, was a duplicate, or came from a
     * controller that does not own the route.
     */
    fun offer(controller: Int, sequence: Int, frameCount: Int, pcm: ByteArray, nowMs: Long): List<Packet> {
        if (ownerController < 0) {
            bindOwner(controller)
        } else if (controller != ownerController) {
            if (nowMs - lastOwnerPacketAtMs < ownerRebindSilenceMs) {
                foreignPackets++
                return emptyList()
            }
            ownerRebinds++
            bindOwner(controller)
        }
        lastOwnerPacketAtMs = nowMs

        if (expectedSequence < 0) expectedSequence = sequence

        var distance = (sequence - expectedSequence) and 0xffff
        if (distance >= 0x8000) {
            // Capture can restart its sequence without tearing down the stream.
            if (sequence < 64 && expectedSequence > 1024) {
                pending.clear()
                expectedSequence = sequence
                distance = 0
            } else {
                // Already played (duplicate or too late for the reorder window).
                packetsOutOfOrder++
                return emptyList()
            }
        }
        if (distance > 0) packetsOutOfOrder++
        pending.putIfAbsent(sequence, Packet(frameCount, pcm))

        // Wait briefly for a missing 3 ms block. If it really was lost, skip
        // only after enough newer packets prove that waiting would add latency.
        if (!pending.containsKey(expectedSequence) &&
            pending.size >= reorderWindowPackets) {
            val next = pending.keys.minByOrNull { (it - expectedSequence) and 0xffff }
            if (next != null) {
                packetsLost += (next - expectedSequence) and 0xffff
                expectedSequence = next
            }
        }

        val ready = ArrayList<Packet>()
        while (true) {
            val packet = pending.remove(expectedSequence) ?: break
            ready.add(packet)
            expectedSequence = (expectedSequence + 1) and 0xffff
        }
        return ready
    }

    private fun bindOwner(controller: Int) {
        ownerController = controller
        expectedSequence = -1
        pending.clear()
    }
}
