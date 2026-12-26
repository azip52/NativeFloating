package io.github.azip52.nativefloating;

/** A lease belongs to a single owner binder. Each activation has a new generation. */
final class ViewportSession {
    private enum Phase { CAPTURED, STARTING, PRESENTED, PARKED, RELEASING }
    private Phase phase = Phase.CAPTURED;
    private long generation;
    private boolean restoreOnRelease;

    long generation() { return generation; }
    boolean active() { return phase == Phase.STARTING || phase == Phase.PRESENTED; }
    boolean presented() { return phase == Phase.PRESENTED; }
    boolean releasing() { return phase == Phase.RELEASING; }

    boolean start(long next) {
        if (releasing() || next <= generation) return false;
        generation = next;
        phase = Phase.STARTING;
        return true;
    }

    boolean accepts(long current) {
        return active() && generation == current;
    }

    void presented(long current) {
        if (accepts(current)) phase = Phase.PRESENTED;
    }

    boolean park(long current) {
        if (releasing() || current < generation) return false;
        generation = current;
        phase = Phase.PARKED;
        return true;
    }

    boolean release(long current) {
        if (current < generation) return false;
        if (!releasing()) {
            restoreOnRelease = active();
            phase = Phase.RELEASING;
        }
        return true;
    }

    boolean restoreOnRelease() { return restoreOnRelease; }
}
