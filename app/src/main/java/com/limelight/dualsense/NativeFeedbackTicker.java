// SPDX-License-Identifier: GPL-3.0-or-later
package com.limelight.dualsense;

/**
 * Pure state machine behind the native feedback policy ticker in {@code Game}.
 *
 * <p>It owns the part that is easy to get wrong and hard to test inside an Activity: the
 * request/ACK handshake, the 2 s renewals, the 2 s bounded retry after a failed send, immediate
 * ACK invalidation when the desired state changes, and the generation guard that stops a tick
 * already in flight from re-admitting the network after teardown or reconnect.
 *
 * <p>All time is passed in by the caller (the Activity uses
 * {@link android.os.SystemClock#elapsedRealtime()}), so tests can drive it with a fake clock and
 * fake sender/network callbacks. No Android types are referenced here.</p>
 *
 * <p>Threading: {@code tick()}, {@code onConnected()} and {@code suspend()} run on the activity's
 * main thread, while {@code onAck()} is called from the moonlight control-stream callback thread
 * and the accessors may be read from the UI thread. Every mutable field is therefore volatile so
 * an ACK written on the callback thread is visible to the next tick and a queued tick from an old
 * generation sees the teardown flag. The state machine is otherwise driven by the main-thread
 * tick; an ACK that races with a renewal is ignored by request id and answered by the renewal.
 * </p>
 */
public final class NativeFeedbackTicker {
    /** Returns &gt; 0 when the policy request was handed to the host stream. */
    public interface Sender {
        int send(boolean enabled, int requestId);
    }

    /** Mirrors {@code DualSenseAudioBridge.setNetworkAllowed}. */
    public interface NetworkGate {
        void setNetworkAllowed(boolean allowed);
    }

    /** Same-state renewal cadence while the host has not acknowledged anything new. */
    public static final long RENEW_INTERVAL_MS = 2000;
    /** Bounded retry after a failed send; the request id/state does not advance on failure. */
    public static final long RETRY_INTERVAL_MS = 2000;
    /** An ACK older than this no longer admits native feedback traffic. */
    public static final long ACK_TTL_MS = 6000;

    private final NativeFeedbackPolicy policy = new NativeFeedbackPolicy();
    private final Sender sender;
    private final NetworkGate gate;

    // Written by the main-thread tick/onConnected/suspend and read from the control-stream
    // thread (requestId) and the UI thread; onAck() writes ackEnabled/lastAckMs from that
    // control-stream thread. volatile keeps all of those hand-offs visible (see class doc).
    private volatile boolean requested;
    private volatile int requestId;
    private volatile long lastSentMs;
    private volatile long nextAttemptMs;
    private volatile long lastAckMs;
    private volatile boolean ackEnabled;
    private volatile boolean suspended;
    private volatile int generation;

    public NativeFeedbackTicker(Sender sender, NetworkGate gate) {
        if (sender == null || gate == null) {
            throw new NullPointerException("sender and gate are required");
        }
        this.sender = sender;
        this.gate = gate;
    }

    /**
     * A host connection (re)started: fresh recovery window and a new generation. The previously
     * requested state is deliberately kept: the first tick re-sends it with a new request id and
     * the old ACK stays invalid until the host answers.
     */
    public void onConnected() {
        generation++;
        suspended = false;
        policy.reset();
        lastAckMs = 0;
        lastSentMs = 0;
        nextAttemptMs = 0;
        ackEnabled = false;
    }

    /**
     * Teardown/suspend. Bumps the generation so a tick that already read its inputs and is waiting
     * on the sender must fail its post-send check and revoke network admission.
     */
    public void suspend() {
        generation++;
        suspended = true;
    }

    public int generation() {
        return generation;
    }

    public boolean isSuspended() {
        return suspended;
    }

    /**
     * Run one tick.
     *
     * @param observedGeneration value of {@link #generation()} captured before reading the inputs
     *                           of this tick; a teardown or reconnect in between invalidates it
     * @param connected          whether the host stream is still connected
     * @param nowMs              monotonic time source in milliseconds
     * @return true when the tick completed and the caller should schedule the next one
     */
    public boolean tick(int observedGeneration, boolean connected, long nowMs,
                        String mode, boolean nativeEnabled, boolean audioRouteEnabled,
                        int videoKbps, boolean poor, int rttMs) {
        if (!connected || suspended || observedGeneration != generation) {
            return false;
        }
        boolean enabled = policy.evaluate(mode, nativeEnabled, audioRouteEnabled,
                videoKbps, poor, rttMs, nowMs);
        // A desired-state change invalidates any old enabled ACK before the
        // send can be blocked or delayed. A fresh ACK for the new request is
        // required; same-state 2 s renewals keep the current admission.
        if (enabled != requested) {
            ackEnabled = false;
            lastAckMs = 0;
        }
        if (nowMs >= nextAttemptMs &&
                (nowMs - lastSentMs >= RENEW_INTERVAL_MS || enabled != requested)) {
            int candidate = (requestId + 1) & 0xffff;
            if (sender.send(enabled, candidate) > 0) {
                requested = enabled;
                requestId = candidate;
                lastSentMs = nowMs;
            }
            // Failed sends do not advance the request ID/state; retry with
            // a bounded two-second backoff instead of pretending success.
            nextAttemptMs = nowMs + RETRY_INTERVAL_MS;
        }
        if (suspended || observedGeneration != generation) {
            gate.setNetworkAllowed(false);
            return false;
        }
        gate.setNetworkAllowed(enabled && ackEnabled && nowMs - lastAckMs < ACK_TTL_MS);
        return true;
    }

    /**
     * Host acknowledged a policy request. Only the currently outstanding request id counts;
     * stale ACKs from an earlier request are ignored.
     */
    public void onAck(int ackRequestId, boolean enabled, long nowMs) {
        if (ackRequestId != requestId) {
            return;
        }
        ackEnabled = enabled;
        lastAckMs = nowMs;
    }

    /** True while an enabled request has no fresh ACK from the host. */
    public boolean isWaitingForHostAck(long nowMs) {
        return requested && (lastAckMs == 0 || nowMs - lastAckMs >= ACK_TTL_MS);
    }

    public String reason() {
        return policy.reason();
    }

    public boolean isRequested() {
        return requested;
    }

    public int requestId() {
        return requestId;
    }

    public boolean isAckEnabled() {
        return ackEnabled;
    }
}
