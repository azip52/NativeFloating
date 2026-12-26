package io.github.azip52.nativefloating;

/** One bounded wait between Home and activation of a player whose surface must first stop. */
final class MediaHandoff {
    enum Step { WAIT, ENTER, CANCEL }
    private final long expiresAt;
    private long deadline;
    private boolean done;

    MediaHandoff(long expiresAt) {
        this.expiresAt = expiresAt;
    }

    boolean waiting() { return deadline != 0 && !done; }
    long deadline() { return deadline; }

    Step observe(long now, boolean sameActivity, boolean ready, boolean retryable) {
        if (done) return Step.CANCEL;
        if (deadline == 0) deadline = Math.min(now + 1200, expiresAt);
        if (now < deadline && sameActivity) {
            if (ready) {
                done = true;
                return Step.ENTER;
            }
            if (retryable) return Step.WAIT;
        }
        done = true;
        return Step.CANCEL;
    }
}
