package io.github.azip52.nativefloating;

import java.util.Locale;

/** One touch stream. All distances are in the current logical display's coordinates. */
final class OverviewSwipe {
    enum Result {
        NATIVE_TARGET, BELOW_THRESHOLD, CANDIDATE
    }

    enum Edge { BOTTOM, LEFT, RIGHT }
    enum Phase { HIDDEN, PENDING, HINT, GUIDE, READY, NATIVE }

    record Screen(int width, int height, int rotation, Edge edge) {
        int length() { return edge == Edge.BOTTOM ? height : width; }
        float boundary() { return length() / 3f; }
        float remaining(float x, float y) {
            return switch (edge) {
                case BOTTOM -> y;
                case LEFT -> width - x;
                case RIGHT -> x;
            };
        }
        float across(float x, float y) { return edge == Edge.BOTTOM ? x : y; }

        // Quarter turns from the input viewport into the launcher's buffer. A portrait
        // launcher can stay portrait while Android rotates its surface over a landscape app.
        int turnsToRoot(int rootWidth, int rootHeight, int rootRotation) {
            int delta = (rotation - rootRotation + 4) % 4;
            boolean swapped = (width > height) != (rootWidth > rootHeight);
            if (swapped && delta % 2 == 0) return rotation == 3 ? 3 : 1;
            if (!swapped && delta % 2 != 0) return 0;
            return delta;
        }
    }

    private final Screen screen;
    private final float startAcross;
    private Phase phase = Phase.HIDDEN;
    private float progress;
    private boolean thresholdFeedbackRequested;

    OverviewSwipe(Screen screen, float startX, float startY) {
        this.screen = screen;
        startAcross = screen.across(startX, startY);
    }

    Phase phase() { return phase; }
    Screen screen() { return screen; }

    static int creationTaskId(int[] runningTasks, int expandedTaskId) {
        int candidate = -1;
        if (runningTasks != null) {
            for (int id : runningTasks) {
                if (id <= 0) {
                    return -1;
                }
                if (id != expandedTaskId) {
                    if (candidate != -1) {
                        return -1;
                    }
                    candidate = id;
                }
            }
        }
        return candidate;
    }

    static boolean useClosingTask(int[] runningTasks, int expandedTaskId, int expandedAtStart, int closingId) {
        return expandedTaskId > 0 && expandedAtStart == expandedTaskId && closingId > 0 && closingId != expandedTaskId
                && runningTasks != null && runningTasks.length == 1 && runningTasks[0] == expandedTaskId;
    }

    void observe(Screen current, float x, float y) {
        if (phase == Phase.NATIVE) return;
        if (!screen.equals(current) || screen.width <= 0 || screen.height <= 0
                || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(startAcross)) {
            phase = Phase.NATIVE;
            return;
        }
        // A deliberate cross-axis swipe belongs to Quickstep for the rest of this stream.
        float across = Math.abs(screen.across(x, y) - startAcross);
        int span = screen.edge == Edge.BOTTOM ? screen.width : screen.height;
        if (across >= Math.min(span / 5f, screen.length() / 4f)) {
            phase = Phase.NATIVE;
            return;
        }
        float remaining = screen.remaining(x, y);
        progress = 1f - remaining / screen.length();
        // Only the preview has a small return tolerance. The visible activation edge is exact.
        boolean preview = phase == Phase.GUIDE || phase == Phase.READY;
        if (remaining <= screen.boundary()) phase = Phase.READY;
        else if (progress >= (preview ? .495f : .5f)) phase = Phase.GUIDE;
        else if (progress < 1f / 6f) phase = Phase.HIDDEN;
        else if (preview || phase == Phase.HINT || remaining <= 2f * screen.boundary()) phase = Phase.HINT;
        else phase = Phase.PENDING;
    }

    // A short Home flick never opens a hint window. A stationary finger can enter overview
    // without another MOVE; Quickstep reports that change on the next overview draw.
    void overviewPaused() {
        if (phase == Phase.PENDING) phase = Phase.HINT;
    }

    Result classify(String nativeEndTarget) {
        if (phase == Phase.NATIVE || (!"HOME".equals(nativeEndTarget) && !"RECENTS".equals(nativeEndTarget))) {
            return Result.NATIVE_TARGET;
        }
        return phase == Phase.READY ? Result.CANDIDATE : Result.BELOW_THRESHOLD;
    }

    boolean needsThresholdFeedback() {
        return !thresholdFeedbackRequested && phase == Phase.READY;
    }

    void requestThresholdFeedback() {
        thresholdFeedbackRequested = true;
    }

    String diagnosticProgress() {
        return String.format(Locale.ROOT, " up=%.3f", progress);
    }
}
