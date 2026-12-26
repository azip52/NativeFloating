package io.github.azip52.nativefloating;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class OverviewSwipeTest {
    @Test
    public void staleExpandedOnlySnapshotUsesTheTaskLeavingFullscreenInThisGesture() {
        assertTrue(OverviewSwipe.useClosingTask(new int[]{11}, 11, 11, 22));
    }

    @Test
    public void transitionCannotOverrideNormalOrAmbiguousTargetsOrASwitchedFloat() {
        assertFalse(OverviewSwipe.useClosingTask(new int[]{22}, 11, 11, 22));
        assertFalse(OverviewSwipe.useClosingTask(new int[]{11, 22, 33}, 11, 11, 22));
        assertFalse(OverviewSwipe.useClosingTask(new int[]{33}, 33, 11, 22));
        assertFalse(OverviewSwipe.useClosingTask(new int[]{11}, 11, 11, -1));
        assertFalse(OverviewSwipe.useClosingTask(new int[]{11}, 11, 11, 11));
        assertFalse(OverviewSwipe.useClosingTask(new int[0], 11, 11, 22));
    }

    @Test
    public void fullScreenAppIsTheCandidateWithAnExistingFloatingTask() {
        assertEquals(22, OverviewSwipe.creationTaskId(new int[]{22}, 11));
        assertEquals(22, OverviewSwipe.creationTaskId(new int[]{11, 22}, 11));
        assertEquals(22, OverviewSwipe.creationTaskId(new int[]{22, 11}, 11));
        assertEquals(22, OverviewSwipe.creationTaskId(new int[]{22}, -1));
    }

    @Test
    public void ambiguousOrMissingTargetsKeepTheNativeGesture() {
        assertEquals(-1, OverviewSwipe.creationTaskId(new int[]{11}, 11));
        assertEquals(-1, OverviewSwipe.creationTaskId(new int[]{11, 22, 33}, 11));
        assertEquals(-1, OverviewSwipe.creationTaskId(new int[]{22, 33}, -1));
        assertEquals(-1, OverviewSwipe.creationTaskId(new int[]{-1, 22}, 11));
        assertEquals(-1, OverviewSwipe.creationTaskId(null, 11));
    }

    private static final OverviewSwipe.Screen PHONE =
            new OverviewSwipe.Screen(1080, 2400, 0, OverviewSwipe.Edge.BOTTOM);

    @Test
    public void ordinaryHomeAndOverviewSwipesStayBelowTheThreshold() {
        var swipe = new OverviewSwipe(PHONE, 540, 2395);
        swipe.observe(PHONE, 540, 2180);
        assertEquals(OverviewSwipe.Phase.HIDDEN, swipe.phase());
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("HOME"));
        swipe.observe(PHONE, 540, 1500);
        assertEquals(OverviewSwipe.Phase.HINT, swipe.phase());
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
    }

    @Test
    public void shortFlickDoesNotFlashTheHintButHoldingAtTheSamePointDoes() {
        var swipe = new OverviewSwipe(PHONE, 540, 2392);
        swipe.observe(PHONE, 540, 1904);
        assertEquals(OverviewSwipe.Phase.PENDING, swipe.phase());
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("HOME"));
        swipe.overviewPaused();
        assertEquals(OverviewSwipe.Phase.HINT, swipe.phase());
        swipe.observe(PHONE, 540, 1880);
        assertEquals(OverviewSwipe.Phase.HINT, swipe.phase());
        swipe.observe(PHONE, 540, 700);
        swipe.overviewPaused();
        assertEquals(OverviewSwipe.Phase.READY, swipe.phase());
    }

    @Test
    public void continuousSwipeAndReturnFromGuideNeedNoPause() {
        var swipe = new OverviewSwipe(PHONE, 540, 2390);
        swipe.observe(PHONE, 540, 1601);
        assertEquals(OverviewSwipe.Phase.PENDING, swipe.phase());
        swipe.observe(PHONE, 540, 1600);
        assertEquals(OverviewSwipe.Phase.HINT, swipe.phase());
        swipe.observe(PHONE, 540, 1100);
        swipe.observe(PHONE, 540, 1904);
        assertEquals(OverviewSwipe.Phase.HINT, swipe.phase());
        swipe.observe(PHONE, 540, 2280);
        assertEquals(OverviewSwipe.Phase.HIDDEN, swipe.phase());
    }

    @Test
    public void exactThirdIsIndependentOfStartAndResolution() {
        for (int height : new int[]{1600, 2400, 2404, 3200, 3840}) {
            var screen = new OverviewSwipe.Screen(1080, height, 0, OverviewSwipe.Edge.BOTTOM);
            for (int inset : new int[]{1, 14, 60}) {
                var swipe = new OverviewSwipe(screen, 540, height - inset);
                swipe.observe(screen, 540, height / 3f + .1f);
                assertEquals(OverviewSwipe.Phase.GUIDE, swipe.phase());
                assertFalse(swipe.needsThresholdFeedback());
                swipe.observe(screen, 540, height / 3f);
                assertTrue(swipe.needsThresholdFeedback());
                assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("RECENTS"));
                assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("HOME"));
            }
        }
    }

    @Test
    public void halfScreenHysteresisOnlyAffectsPreview() {
        var swipe = new OverviewSwipe(PHONE, 300, 2380);
        swipe.observe(PHONE, 300, 1201);
        assertEquals(OverviewSwipe.Phase.HINT, swipe.phase());
        swipe.observe(PHONE, 300, 1200);
        assertEquals(OverviewSwipe.Phase.GUIDE, swipe.phase());
        swipe.observe(PHONE, 300, 1203);
        assertEquals(OverviewSwipe.Phase.GUIDE, swipe.phase());
        swipe.observe(PHONE, 300, 1213);
        assertEquals(OverviewSwipe.Phase.HINT, swipe.phase());
        swipe.observe(PHONE, 300, 800);
        assertEquals(OverviewSwipe.Phase.READY, swipe.phase());
        swipe.observe(PHONE, 300, 801);
        assertEquals(OverviewSwipe.Phase.GUIDE, swipe.phase());
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
    }

    @Test
    public void bothSideNavigationBarsFollowTheOppositeThird() {
        for (var edge : new OverviewSwipe.Edge[]{OverviewSwipe.Edge.LEFT, OverviewSwipe.Edge.RIGHT}) {
            boolean left = edge == OverviewSwipe.Edge.LEFT;
            var screen = new OverviewSwipe.Screen(2400, 1080, left ? 1 : 3, edge);
            var swipe = new OverviewSwipe(screen, left ? 15 : 2395, 500);
            swipe.observe(screen, 1200, 510);
            assertEquals(OverviewSwipe.Phase.GUIDE, swipe.phase());
            swipe.observe(screen, left ? 1600 : 800, 510);
            assertEquals(OverviewSwipe.Phase.READY, swipe.phase());
            swipe.observe(screen, left ? 1599 : 801, 510);
            assertEquals(OverviewSwipe.Phase.GUIDE, swipe.phase());
        }
    }

    @Test
    public void fixedPortraitLauncherDoesNotChangeLandscapeGestureCoordinates() {
        for (int rotation : new int[]{1, 3}) {
            var screen = new OverviewSwipe.Screen(2404, 1080, rotation, OverviewSwipe.Edge.BOTTOM);
            var swipe = new OverviewSwipe(screen, 1180, 1076);
            swipe.observe(screen, 1180, 540);
            assertEquals(OverviewSwipe.Phase.GUIDE, swipe.phase());
            assertEquals(rotation, screen.turnsToRoot(1080, 2404, 0));
            assertEquals(rotation, screen.turnsToRoot(1080, 2404, rotation));
            assertEquals(0, screen.turnsToRoot(2404, 1080, rotation));
            swipe.observe(screen, 1180, 361);
            assertFalse(swipe.needsThresholdFeedback());
            swipe.observe(screen, 1180, 360);
            assertTrue(swipe.needsThresholdFeedback());
        }
    }

    @Test
    public void rotationOrInvalidInputCancelsTheWholeStream() {
        var rotated = new OverviewSwipe.Screen(1080, 2400, 2, OverviewSwipe.Edge.BOTTOM);
        var swipe = new OverviewSwipe(PHONE, 540, 2390);
        swipe.observe(PHONE, 540, 500);
        swipe.observe(rotated, 540, 500);
        swipe.observe(PHONE, 540, 500);
        assertEquals(OverviewSwipe.Result.NATIVE_TARGET, swipe.classify("HOME"));
        swipe = new OverviewSwipe(PHONE, 540, 2390);
        swipe.observe(PHONE, 540, Float.NaN);
        assertFalse(swipe.needsThresholdFeedback());
        assertEquals(OverviewSwipe.Result.NATIVE_TARGET, swipe.classify("RECENTS"));
    }

    @Test
    public void quickSwitchRestoresNativeEvenWhenTheFingerReturnsToCenter() {
        var swipe = new OverviewSwipe(PHONE, 540, 2390);
        swipe.observe(PHONE, 570, 750);
        assertEquals(OverviewSwipe.Result.NATIVE_TARGET, swipe.classify("NEW_TASK"));
        swipe.observe(PHONE, 790, 750);
        assertEquals(OverviewSwipe.Phase.NATIVE, swipe.phase());
        swipe.observe(PHONE, 540, 500);
        assertEquals(OverviewSwipe.Result.NATIVE_TARGET, swipe.classify("HOME"));
    }

    @Test
    public void thresholdRequestsFeedbackDuringTheSwipeOnlyOnce() {
        var swipe = new OverviewSwipe(PHONE, 540, 2350);
        swipe.observe(PHONE, 540, 900);
        assertFalse(swipe.needsThresholdFeedback());
        swipe.observe(PHONE, 540, 790);
        assertTrue(swipe.needsThresholdFeedback());
        swipe.requestThresholdFeedback();
        swipe.observe(PHONE, 540, 1600);
        assertEquals(OverviewSwipe.Result.BELOW_THRESHOLD, swipe.classify("RECENTS"));
        assertFalse(swipe.needsThresholdFeedback());
        swipe.observe(PHONE, 540, 750);
        assertFalse(swipe.needsThresholdFeedback());
        assertEquals(OverviewSwipe.Result.CANDIDATE, swipe.classify("RECENTS"));
    }
}
