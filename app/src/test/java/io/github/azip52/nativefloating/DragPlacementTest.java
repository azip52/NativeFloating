package io.github.azip52.nativefloating;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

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
    public void longHandleKeepsClearOfTheButtonsInTheSmallestWindow() {
        assertEquals(new DragPlacement.CaptionHandle(37, true), DragPlacement.captionHandle(124, 28, 2, 3, 50));
        assertEquals(new DragPlacement.CaptionHandle(99, false), DragPlacement.captionHandle(248, 28, 2, 3, 50));
    }
}
