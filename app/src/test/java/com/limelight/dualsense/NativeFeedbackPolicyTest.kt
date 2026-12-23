package com.limelight.dualsense

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeFeedbackPolicyTest {
    @Test fun disabledConditionsFailClosed() {
        val policy = NativeFeedbackPolicy()
        assertFalse(policy.evaluate("off", true, true, 50000, false, 5, 1000))
        assertFalse(policy.evaluate("auto", false, true, 50000, false, 5, 1000))
        assertFalse(policy.evaluate("auto", true, false, 50000, false, 5, 1000))
    }

    @Test fun alwaysModeIgnoresBitrateAndQuality() {
        val policy = NativeFeedbackPolicy()
        assertTrue(policy.evaluate("always", true, true, 1000, true, 500, 1000))
    }

    @Test fun boundaryFollowsEffectiveBitrateAndRecoveryWindow() {
        val under = NativeFeedbackPolicy()
        assertFalse(under.evaluate("auto", true, true, 11999, false, 10, 1000))
        assertFalse(under.evaluate("auto", true, true, 11999, false, 10, 30000))

        val atThreshold = NativeFeedbackPolicy()
        assertFalse(atThreshold.evaluate("auto", true, true, 12000, false, 10, 1000))
        assertFalse(atThreshold.evaluate("auto", true, true, 12000, false, 10, 20999))
        assertTrue(atThreshold.evaluate("auto", true, true, 12000, false, 10, 21000))
    }

    @Test fun highLatencyPausesAndRequiresLowerRttToRecover() {
        val policy = NativeFeedbackPolicy()
        assertFalse(policy.evaluate("auto", true, true, 50000, false, 10, 0))
        assertTrue(policy.evaluate("auto", true, true, 50000, false, 10, 20000))
        assertFalse(policy.evaluate("auto", true, true, 50000, true, 10, 21000))
        assertFalse(policy.evaluate("auto", true, true, 50000, false, 120, 22000))
        assertFalse(policy.evaluate("auto", true, true, 50000, false, 100, 23000))
        assertTrue(policy.evaluate("auto", true, true, 50000, false, 100, 43000))
    }

    @Test fun resetRequiresFreshRecoveryWindowForNewSession() {
        val policy = NativeFeedbackPolicy()
        assertFalse(policy.evaluate("auto", true, true, 50000, false, 10, 0))
        assertTrue(policy.evaluate("auto", true, true, 50000, false, 10, 20000))
        policy.reset()
        assertFalse(policy.evaluate("auto", true, true, 50000, false, 10, 21000))
        assertFalse(policy.evaluate("auto", true, true, 50000, false, 10, 40999))
        assertTrue(policy.evaluate("auto", true, true, 50000, false, 10, 41000))
    }
}
