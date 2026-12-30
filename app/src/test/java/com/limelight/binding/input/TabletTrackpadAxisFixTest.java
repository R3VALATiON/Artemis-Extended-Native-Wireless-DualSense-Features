package com.limelight.binding.input;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TabletTrackpadAxisFixTest {
    private static void assertCorrectedMotion(float rawX, float rawY, float expectedX, float expectedY) {
        assertEquals(expectedX, TabletTrackpadAxisFix.pointerDeltaX(rawX, rawY), 0.0001f);
        assertEquals(expectedY, TabletTrackpadAxisFix.pointerDeltaY(rawX, rawY), 0.0001f);
    }

    @Test
    public void detectsOnlyTheAffectedGalaxyTabS6Wifi() {
        assertTrue(TabletTrackpadAxisFix.isAffectedTablet("SM-T860", "gts6lwifi"));
        assertTrue(TabletTrackpadAxisFix.isAffectedTablet(" sm-t860 ", null));
        assertTrue(TabletTrackpadAxisFix.isAffectedTablet("custom model", "gts6lwifi"));
        assertFalse(TabletTrackpadAxisFix.isAffectedTablet("SM-T865", "gts6lte"));
        assertFalse(TabletTrackpadAxisFix.isAffectedTablet("SM-T866", "gts6lte"));
        assertFalse(TabletTrackpadAxisFix.isAffectedTablet("SM-X700", "gts7lwifi"));
        assertFalse(TabletTrackpadAxisFix.isAffectedTablet(null, null));
        assertFalse(TabletTrackpadAxisFix.isAffectedTablet("", ""));
    }

    @Test
    public void undoesClockwiseQuarterTurnForEachDirection() {
        // Raw input says the pointer moved right, but the user's finger went up.
        assertCorrectedMotion(10f, 0f, 0f, -10f);
        // Raw input says down, but the user's finger went right.
        assertCorrectedMotion(0f, 10f, 10f, 0f);
        // Raw input says left, but the user's finger went down.
        assertCorrectedMotion(-10f, 0f, 0f, 10f);
        // Raw input says up, but the user's finger went left.
        assertCorrectedMotion(0f, -10f, -10f, 0f);
    }

    @Test
    public void preservesMagnitudeForDiagonalAndFractionalDeltas() {
        assertCorrectedMotion(3.5f, -7.25f, -7.25f, -3.5f);
        assertEquals(100f, (float) Math.hypot(
                TabletTrackpadAxisFix.pointerDeltaX(60f, 80f),
                TabletTrackpadAxisFix.pointerDeltaY(60f, 80f)), 0.0001f);
        assertCorrectedMotion(0f, 0f, 0f, 0f);
    }
}
