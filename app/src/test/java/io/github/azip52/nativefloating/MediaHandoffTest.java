package io.github.azip52.nativefloating;

import static io.github.azip52.nativefloating.MediaHandoff.Step.*;
import static org.junit.Assert.*;
import org.junit.Test;

public class MediaHandoffTest {
    @Test public void stopWakesExactlyOnce() {
        MediaHandoff entry = new MediaHandoff(3000);
        assertFalse(entry.waiting());
        assertEquals(WAIT, entry.observe(300, true, false, true));
        assertTrue(entry.waiting());
        assertEquals(ENTER, entry.observe(314, true, true, false));
        assertFalse(entry.waiting());
        assertEquals(CANCEL, entry.observe(320, true, true, false));
    }

    @Test public void repeatedBusyCannotExtendDeadline() {
        MediaHandoff entry = new MediaHandoff(3000);
        assertEquals(WAIT, entry.observe(200, true, false, true));
        assertEquals(WAIT, entry.observe(1399, true, false, true));
        assertEquals(1400, entry.deadline());
        assertEquals(CANCEL, entry.observe(1400, true, true, false));
    }

    @Test public void earlierRequestExpiryWins() {
        MediaHandoff entry = new MediaHandoff(950);
        assertEquals(WAIT, entry.observe(900, true, false, true));
        assertEquals(950, entry.deadline());
        assertEquals(CANCEL, entry.observe(951, true, true, false));
    }

    @Test public void changedActivityOrRejectionNeverEnters() {
        assertEquals(CANCEL, new MediaHandoff(2000).observe(100, false, true, true));
        assertEquals(CANCEL, new MediaHandoff(2000).observe(100, true, false, false));
    }
}
