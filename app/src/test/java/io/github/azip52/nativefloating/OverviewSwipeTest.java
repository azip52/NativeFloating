package io.github.azip52.nativefloating;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class OverviewSwipeTest {
    private static final int AXIS_LENGTH = 2400;

    @Test
    public void ordinaryHomeAndOverviewSwipesStayBelowTheThreshold() {
        var swipe = new OverviewSwipe();
        swipe.observe(900, AXIS_LENGTH);
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("HOME"));
        swipe.observe(1300, AXIS_LENGTH);
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
    }

    @Test
    public void reachingTheUpperThirdQualifiesInOneContinuousMovement() {
        var swipe = new OverviewSwipe();
        swipe.observe(1599, AXIS_LENGTH);
        assertFalse(swipe.needsThresholdFeedback());
        swipe.observe(1600, AXIS_LENGTH);
        assertTrue(swipe.needsThresholdFeedback());
        assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("RECENTS"));
        assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("HOME"));
    }

    @Test
    public void backtrackingBelowTheThresholdPreservesNativeGesture() {
        var swipe = new OverviewSwipe();
        swipe.observe(1700, AXIS_LENGTH);
        swipe.observe(1599, AXIS_LENGTH);
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
    }

    @Test
    public void quickSwitchAndInvalidSamplesDoNotQualify() {
        var swipe = new OverviewSwipe();
        swipe.observe(1700, AXIS_LENGTH);
        assertEquals(OverviewSwipe.Result.NATIVE_TARGET, swipe.classify("NEW_TASK"));
        swipe.observe(Float.NaN, AXIS_LENGTH);
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
    }

    @Test
    public void thresholdRequestsFeedbackDuringTheSwipeOnlyOnce() {
        var swipe = new OverviewSwipe();
        swipe.observe(1500, AXIS_LENGTH);
        assertFalse(swipe.needsThresholdFeedback());
        swipe.observe(1610, AXIS_LENGTH);
        assertTrue(swipe.needsThresholdFeedback());
        swipe.requestThresholdFeedback();

        swipe.observe(1550, AXIS_LENGTH);
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
        assertFalse(swipe.needsThresholdFeedback());
        swipe.observe(1750, AXIS_LENGTH);
        assertFalse(swipe.needsThresholdFeedback());
        assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("RECENTS"));
    }

    @Test
    public void floatingNavigationUsesNativeEndTargetsWithoutTheCreationThreshold() {
        assertEquals(OverviewSwipe.FloatingAction.SHRINK, OverviewSwipe.floatingAction("HOME", true));
        assertEquals(OverviewSwipe.FloatingAction.DOCK, OverviewSwipe.floatingAction("RECENTS", true));
        assertEquals(OverviewSwipe.FloatingAction.NATIVE, OverviewSwipe.floatingAction("NEW_TASK", true));
        assertEquals(OverviewSwipe.FloatingAction.NATIVE, OverviewSwipe.floatingAction("LAST_TASK", true));
        assertEquals(OverviewSwipe.FloatingAction.NATIVE, OverviewSwipe.floatingAction("HOME", false));
        assertEquals(OverviewSwipe.FloatingAction.NATIVE, OverviewSwipe.floatingAction("RECENTS", false));
    }
}
