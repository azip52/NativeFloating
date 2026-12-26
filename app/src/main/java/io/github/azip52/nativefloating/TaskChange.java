package io.github.azip52.nativefloating;

/** Pure policy for one WCT, including both sides of an exchange. Times use uptime millis. */
final class TaskChange {
    enum Action { CREATE, RESTORE, MINIMIZE, MAXIMIZE, CLOSE }
    enum State { NONE, UNKNOWN, GONE, EXTERNAL, FOREGROUND, BACKGROUND, FLOATING }
    enum Step { WAIT, PRESENT, COMPLETE, ROLLBACK, RELEASE }

    final long id;
    final Action action;
    final long deadline;
    private long rollbackDeadline;
    private boolean modeConfirmed;

    TaskChange(long id, Action action, long deadline) {
        this.id = id;
        this.action = action;
        this.deadline = deadline;
    }

    boolean expands() {
        return action == Action.CREATE || action == Action.RESTORE;
    }

    boolean docksSource() {
        return expands() || action == Action.MINIMIZE;
    }

    boolean rollingBack() {
        return rollbackDeadline != 0;
    }

    boolean markModeConfirmed() {
        if (modeConfirmed) return false;
        modeConfirmed = true;
        return true;
    }

    Step observe(State source, State target, long now) {
        if (rollingBack()) {
            boolean oldRestored = source == State.NONE || source == State.FLOATING
                    || source == State.GONE || source == State.EXTERNAL;
            boolean newReleased = target != State.FLOATING && target != State.UNKNOWN;
            if (oldRestored && newReleased) return Step.COMPLETE;
            return now >= rollbackDeadline ? Step.RELEASE : Step.WAIT;
        }
        boolean left = source == State.GONE || source == State.EXTERNAL
                || (expands() && source == State.NONE)
                || (action == Action.MAXIMIZE ? source == State.FOREGROUND : source == State.BACKGROUND);
        if (action == Action.MAXIMIZE && (source == State.GONE || source == State.EXTERNAL)) return Step.RELEASE;
        if (left && !expands()) return Step.COMPLETE;
        if (expands() && (target == State.GONE || target == State.EXTERNAL)) return Step.ROLLBACK;
        if (now >= deadline) return expands() ? Step.ROLLBACK : Step.RELEASE;
        if (left && target == State.FLOATING) return Step.PRESENT;
        return Step.WAIT;
    }

    void beginRollback(long deadline) {
        if (rollingBack() || !expands()) throw new IllegalStateException("Invalid rollback");
        rollbackDeadline = deadline;
    }
}
