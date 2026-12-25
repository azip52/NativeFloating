package io.github.azip52.nativefloating;

/** Distinguishes an upward fling from an upward swipe that pauses before release. */
final class FloatingSwipe {
    enum Direction { WAIT, UP, NATIVE }
    enum Action { CANCEL, SHRINK, DOCK }

    private static final long RECENTS_PAUSE_MS = 140;
    private final float startX;
    private final float startY;
    private final float slop;
    private final float minimumTravel;
    private final float pauseSlop;
    private float lastX;
    private float lastY;
    private long lastMotion;

    FloatingSwipe(float x, float y, long time, float slop, float minimumTravel, float pauseSlop) {
        startX = lastX = x;
        startY = lastY = y;
        lastMotion = time;
        this.slop = slop;
        this.minimumTravel = minimumTravel;
        this.pauseSlop = pauseSlop;
    }

    Direction direction(float x, float y) {
        float horizontal = Math.abs(x - startX);
        float upward = startY - y;
        if (Math.max(horizontal, Math.abs(upward)) < slop) {
            return Direction.WAIT;
        }
        return upward > horizontal ? Direction.UP : Direction.NATIVE;
    }

    void move(float x, float y, long time) {
        if (Math.max(Math.abs(x - lastX), Math.abs(y - lastY)) >= pauseSlop) {
            lastX = x;
            lastY = y;
            lastMotion = time;
        }
    }

    Action release(float x, float y, long time) {
        move(x, y, time);
        if (startY - y < minimumTravel || direction(x, y) != Direction.UP) {
            return Action.CANCEL;
        }
        return time - lastMotion >= RECENTS_PAUSE_MS ? Action.DOCK : Action.SHRINK;
    }
}
