package io.github.azip52.nativefloating;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class DragPlacementTest {
    @Test
    public void clampKeepsTheLeadingEdgeReachableForAnOversizedWindow() {
        assertEquals(20, DragPlacement.clamp(100, 20, 10));
    }

    @Test
    public void dropAvoidsAdjacentIconsAndStaysInTheSafeArea() {
        assertEquals(120, DragPlacement.nearestSlot(82, 0, 150, 40, new int[]{40, 80}));
        assertEquals(20, DragPlacement.nearestSlot(-10, 20, 140, 40, new int[]{80}));
        assertEquals(-1, DragPlacement.nearestSlot(25, 0, 50, 40, new int[]{25}));
    }

    @Test
    public void gestureProjectsOntoTheOriginalPortraitOrLandscapeAspect() {
        assertEquals(700, DragPlacement.scaledWidth(600, 1080, 2160, 100, 200, 300, 900));
        assertEquals(660, DragPlacement.scaledWidth(600, 1920, 960, 60, 30, 300, 900));
        assertEquals(500, DragPlacement.scaledWidth(600, 1080, 2160, 100, 200, 550, 500));
    }

    @Test
    public void landscapeAndPortraitFitTheAvailableAreaWithoutChangingAspect() {
        assertEquals(605, DragPlacement.fittingWidth(605, 2404, 1080, 1080, 2020));
        assertEquals(494, DragPlacement.fittingWidth(800, 1080, 2404, 900, 1100));
        assertEquals(605, DragPlacement.fittingWidth(605, 2404, 1080, 900, 500));
    }

    @Test
    public void rightCornerOwnsThePixelTouchThatPreviouslyReachedShell() {
        float density = 390f / 160f;
        var target = DragPlacement.cornerTarget(false, 694, 1617, density);
        int size = DragPlacement.cornerSize(density);
        assertTrue(697.9f >= target.x() && 697.9f < target.x() + size);
        assertTrue(1628.6f >= target.y() && 1628.6f < target.y() + size);
        // Padding grows toward the desktop. The inner edges stay at their old positions.
        assertEquals(631, target.x());
        assertEquals(1554, target.y());
        var left = DragPlacement.cornerTarget(true, 215, 1617, density);
        assertEquals(278, left.x() + size);
        assertEquals(target.y(), left.y());
    }

    @Test
    public void cornerAtTheSafeBoundaryEndsBeforeSystemNavigation() {
        float density = 390f / 160f;
        int margin = DragPlacement.cornerOverhang(density);
        int size = DragPlacement.cornerSize(density);
        var right = DragPlacement.cornerTarget(false, 1080 - margin, 2320 - margin, density);
        var left = DragPlacement.cornerTarget(true, margin, 2320 - margin, density);
        assertEquals(1080, right.x() + size);
        assertEquals(2320, right.y() + size);
        assertEquals(0, left.x());
    }

    @Test
    public void longHandleKeepsClearOfTheButtonsInTheSmallestWindow() {
        assertEquals(new DragPlacement.CaptionHandle(37, true), DragPlacement.captionHandle(124, 28, 2, 3, 50));
        assertEquals(new DragPlacement.CaptionHandle(99, false), DragPlacement.captionHandle(248, 28, 2, 3, 50));
    }
}
