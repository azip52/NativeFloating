package io.github.azip52.nativefloating;

import static org.junit.Assert.*;
import static io.github.azip52.nativefloating.TransitionGate.*;

import org.junit.Test;

public class TransitionGateTest {
    @Test
    public void ignoresUnrelatedChangesAndConsumesOnce() {
        TransitionGate gate = new TransitionGate();
        assertFalse(gate.take(TO_FRONT, 0));
        gate.arm(TO_FRONT, 20);
        assertFalse(gate.take(6, 34));
        assertFalse(gate.take(TO_BACK, 40));
        assertTrue(gate.take(TO_FRONT, 46));
        assertFalse(gate.take(TO_FRONT, 50));
    }

    @Test
    public void newerActionSupersedesOldDirection() {
        TransitionGate gate = new TransitionGate();
        gate.arm(TO_FRONT, 10);
        gate.arm(TO_BACK, 100);
        assertFalse(gate.take(TO_FRONT, 112));
        assertTrue(gate.take(TO_BACK, 131));
    }

    @Test
    public void cancelledOperationCannotMaskLaterTaskSwitches() {
        TransitionGate gate = new TransitionGate();
        gate.arm(TO_BACK, 1);
        assertFalse(gate.take(TO_BACK, 2001));
    }
}
