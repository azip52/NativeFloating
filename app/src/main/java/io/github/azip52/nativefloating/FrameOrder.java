package io.github.azip52.nativefloating;

/** WM can finish more than one redraw in one transaction. An older draw may never undo a newer pose. */
final class FrameOrder {
    private long issued;
    private long applied;

    long request() { return ++issued; }
    boolean pending() { return issued > applied; }
    void invalidate() { applied = ++issued; }

    boolean complete(long sequence) {
        if (sequence <= applied || sequence > issued) return false;
        applied = sequence;
        return true;
    }
}
