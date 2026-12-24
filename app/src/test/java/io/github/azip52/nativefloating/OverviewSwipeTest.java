package io.github.azip52.nativefloating;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class OverviewSwipeTest {
    private static final int AXIS_LENGTH = 2400;

    @Test
    public void longFlingWithoutOverviewKeepsNativeHome() {
        var swipe = new OverviewSwipe();
        swipe.observe(1300, AXIS_LENGTH, false);
        assertEquals(OverviewSwipe.Result.NO_OVERVIEW, swipe.classify("HOME"));
    }

    @Test
    public void releasingAtOverviewDoesNotQualifyWithoutFurtherMovement() {
        var swipe = new OverviewSwipe();
        swipe.observe(900, AXIS_LENGTH, true);
        swipe.observe(903, AXIS_LENGTH, true);
        assertEquals(OverviewSwipe.Result.NOT_CONTINUED, swipe.classify("RECENTS"));
    }

    @Test
    public void continuingPastOneQuarterQualifiesForHomeOrRecents() {
        var swipe = new OverviewSwipe();
        swipe.observe(450, AXIS_LENGTH, true);
        swipe.observe(660, AXIS_LENGTH, false);
        assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("RECENTS"));
        assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("HOME"));
    }

    @Test
    public void exactThresholdAndBacktrackingPreserveNativeGesture() {
        var swipe = new OverviewSwipe();
        swipe.observe(420, AXIS_LENGTH, true);
        swipe.observe(940, AXIS_LENGTH, false);
        swipe.observe(600, AXIS_LENGTH, false);
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
    }

    @Test
    public void aShortButDeliberateMoveAfterOverviewQualifies() {
        var swipe = new OverviewSwipe();
        swipe.observe(700, AXIS_LENGTH, true);
        swipe.observe(710, AXIS_LENGTH, true);
        assertEquals(OverviewSwipe.Result.NOT_CONTINUED, swipe.classify("RECENTS"));
        swipe.observe(715, AXIS_LENGTH, true);
        assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("RECENTS"));
    }

    @Test
    public void quickSwitchAndInvalidSamplesDoNotQualify() {
        var swipe = new OverviewSwipe();
        swipe.observe(480, AXIS_LENGTH, true);
        swipe.observe(940, AXIS_LENGTH, true);
        assertEquals(OverviewSwipe.Result.NATIVE_TARGET, swipe.classify("NEW_TASK"));
        swipe.observe(Float.NaN, AXIS_LENGTH, true);
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
    }

    @Test
    public void thresholdRequestsFeedbackDuringTheSwipeOnlyOnce() {
        var swipe = new OverviewSwipe();
        swipe.observe(430, AXIS_LENGTH, true);
        assertFalse(swipe.needsThresholdFeedback());
        swipe.observe(660, AXIS_LENGTH, true);
        assertTrue(swipe.needsThresholdFeedback());
        swipe.requestThresholdFeedback();

        swipe.observe(560, AXIS_LENGTH, true);
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
        assertFalse(swipe.needsThresholdFeedback());
        swipe.observe(680, AXIS_LENGTH, true);
        assertFalse(swipe.needsThresholdFeedback());
        assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("RECENTS"));
    }
}
