package io.github.azip52.nativefloating;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class DragPlacementTest {
    @Test
    public void portraitTaskCanShrinkAndGrowOnALandscapeDisplay() {
        int portraitWidth = DragPlacement.portraitWidth(2560, 1440);
        assertEquals(DragPlacement.portraitWidth(1440, 2560), portraitWidth);
        assertEquals(1440, portraitWidth);
        int maximum = DragPlacement.fittingWidth(1210, 1200, 2600, 1800, 1250);
        int smaller = DragPlacement.resizeFromCorner(maximum, 1200, 2600, -80, -170,
                portraitWidth, 1800, 1250);
        assertTrue(smaller < maximum);
        assertEquals(maximum, DragPlacement.resizeFromCorner(smaller, 1200, 2600, 250, 550,
                portraitWidth, 1800, 1250));
        assertEquals(403, DragPlacement.resizeFromCorner(maximum, 1200, 2600, -900, -1900,
                portraitWidth, 1800, 1250));
    }

    @Test
    public void bottomCornerHitboxEndsBeforeTheMandatoryGestureStrip() {
        float density = 2.5f;
        int navigationTop = 1060;
        int bottom = navigationTop - DragPlacement.cornerOverhang(density);
        for (boolean left : new boolean[]{true, false}) {
            var corner = DragPlacement.cornerTarget(left, 800, bottom, density);
            assertEquals(navigationTop, corner.y() + DragPlacement.cornerSize(density));
            assertTrue(corner.y() < bottom);
        }
    }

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
    public void captionFitsExactlyAtTheSingleRowBoundary() {
        assertEquals(-1, DragPlacement.captionOffset(145, 28, 2, 3, 50));
        assertEquals(63, DragPlacement.captionOffset(146, 28, 2, 3, 50));
        assertEquals(99, DragPlacement.captionOffset(248, 28, 2, 3, 50));
        // Independently rounded pixels at 390 dpi, including the handle's 2 px border.
        assertEquals(-1, DragPlacement.captionOffset(353, 68, 5, 7, 121));
        assertEquals(153, DragPlacement.captionOffset(354, 68, 5, 7, 121));
    }
}
