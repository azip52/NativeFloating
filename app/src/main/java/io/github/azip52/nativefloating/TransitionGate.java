package io.github.azip52.nativefloating;

/** One explicit activation or exit may mask one direct Shell visibility change. */
final class TransitionGate {
    static final int TO_FRONT = 3;
    static final int TO_BACK = 4;
    private int expected;
    private long deadline;

    void arm(int mode, long now) {
        expected = mode;
        deadline = now + 2000;
    }

    boolean take(int mode, long now) {
        if (expected == 0 || mode != expected || now >= deadline) return false;
        expected = 0;
        return true;
    }
}
