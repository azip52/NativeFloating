package io.github.azip52.nativefloating;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class FloatingSwipeTest {
    private final FloatingSwipe swipe = new FloatingSwipe(500, 800, 0, 16, 64, 6);

    @Test
    public void stationaryFingerAndHorizontalQuickSwitchStayWithQuickstep() {
        assertEquals(FloatingSwipe.Direction.WAIT, swipe.direction(501, 800));
        assertEquals(FloatingSwipe.Direction.NATIVE, swipe.direction(529, 788));
        assertEquals(FloatingSwipe.Direction.NATIVE, swipe.direction(500, 830));
    }

    @Test
    public void upwardSwipeWithoutPauseShrinksEvenWhenItStartsDiagonally() {
        assertEquals(FloatingSwipe.Direction.UP, swipe.direction(510, 779));
        swipe.move(512, 687, 100);
        assertEquals(FloatingSwipe.Action.SHRINK, swipe.release(513, 665, 127));
    }

    @Test
    public void upwardSwipePausedBeforeReleaseDocksDespiteTouchJitter() {
        swipe.move(505, 670, 90);
        swipe.move(506, 669, 190);
        assertEquals(FloatingSwipe.Action.DOCK, swipe.release(503, 670, 231));
    }

    @Test
    public void renewedMovementAfterPauseClearsRecentsDecision() {
        swipe.move(502, 670, 90);
        swipe.move(502, 670, 265);
        assertEquals(FloatingSwipe.Action.SHRINK, swipe.release(502, 640, 280));
    }

    @Test
    public void swipePulledBackBelowMinimumTravelCancels() {
        swipe.move(500, 690, 90);
        assertEquals(FloatingSwipe.Action.CANCEL, swipe.release(501, 745, 270));
    }
}
