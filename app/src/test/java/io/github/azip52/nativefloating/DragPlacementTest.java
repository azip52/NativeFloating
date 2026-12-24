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
}
