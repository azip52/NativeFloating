package io.github.azip52.nativefloating;

import static org.junit.Assert.*;

import org.junit.Test;

public class ViewportSessionTest {
    private final ViewportSession session = new ViewportSession();

    @Test
    public void abandonedCaptureDoesNotChangeSystemGeometry() {
        assertFalse(session.active());
        assertTrue(session.release(0));
        assertFalse(session.restoreOnRelease());
        assertFalse(session.start(1));
    }

    @Test
    public void layoutIsActiveBeforeFirstPresentation() {
        assertTrue(session.start(1));
        assertTrue(session.active());
        assertFalse(session.presented());
        session.presented(1);
        assertTrue(session.presented());
    }

    @Test
    public void parkedTaskCannotReceiveLateRepairs() {
        assertTrue(session.start(1));
        session.presented(1);
        assertTrue(session.park(1));
        session.presented(1);
        assertFalse(session.active());
        assertFalse(session.presented());
        assertFalse(session.accepts(1));
        assertTrue(session.release(1));
        assertFalse(session.restoreOnRelease());
    }

    @Test
    public void previousCycleCannotRetireOrMoveRestoredTask() {
        session.start(1);
        session.park(1);
        assertTrue(session.start(2));
        assertFalse(session.start(2));
        assertFalse(session.park(1));
        assertFalse(session.release(1));
        session.presented(1);
        assertFalse(session.presented());
        assertTrue(session.accepts(2));
    }

    @Test
    public void retryAfterLostReplyKeepsCleanupObligation() {
        session.start(1);
        assertTrue(session.release(1));
        assertTrue(session.restoreOnRelease());
        assertTrue(session.release(1));
        assertTrue(session.restoreOnRelease());
        assertFalse(session.accepts(1));
        assertFalse(session.start(2));
    }
}
