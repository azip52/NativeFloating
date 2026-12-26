package io.github.azip52.nativefloating;

/** One outstanding WM redraw. A superseded sync sequence can lose the buffer it was waiting for. */
final class FrameOrder {
    private long issued;
    private long applied;

    long request() {
        if (pending()) throw new IllegalStateException("Draw still pending");
        return ++issued;
    }
    boolean pending() { return issued > applied; }
    void invalidate() { applied = ++issued; }

    boolean complete(long sequence) {
        if (sequence <= applied || sequence > issued) return false;
        applied = sequence;
        return true;
    }
}
