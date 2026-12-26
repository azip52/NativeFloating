package io.github.azip52.nativefloating;

import static org.junit.Assert.*;
import org.junit.Test;

public class FrameOrderTest {
    @Test public void lateDrawCannotUndoNewerGeometry() {
        FrameOrder order = new FrameOrder();
        long old = order.request();
        order.invalidate();
        long next = order.request();
        assertTrue(order.complete(next));
        assertFalse(order.complete(old));
        assertFalse(order.complete(next));
        assertFalse(order.pending());
    }

    @Test public void moreInputMustWaitForThePendingBuffer() {
        FrameOrder order = new FrameOrder();
        long one = order.request();
        assertThrows(IllegalStateException.class, order::request);
        assertTrue(order.complete(one));
        long two = order.request();
        assertTrue(order.pending());
        assertTrue(order.complete(two));
        assertFalse(order.pending());
    }

    @Test public void retiringOrMovingImmediatelyInvalidatesDelayedDraw() {
        FrameOrder order = new FrameOrder();
        long old = order.request();
        order.invalidate();
        long current = order.request();
        assertFalse(order.complete(old));
        assertTrue(order.pending());
        assertTrue(order.complete(current));
    }
}
