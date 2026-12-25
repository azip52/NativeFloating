package io.github.azip52.nativefloating;

import java.util.Locale;

/** Classifies one continuous native gesture from its normalized navigation-axis samples. */
final class OverviewSwipe {
    enum Result {
        NATIVE_TARGET, BELOW_THRESHOLD, CANDIDATE
    }

    // Starting at the bottom, two thirds of the navigation axis lands near the upper third.
    private static final float THRESHOLD = 2f / 3f;

    private float progress;
    private boolean thresholdFeedbackRequested;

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

    void observe(float upwardDisplacement, int axisLength) {
        if (!Float.isFinite(upwardDisplacement) || axisLength <= 0) {
            progress = 0f;
            return;
        }
        progress = upwardDisplacement / axisLength;
    }

    Result classify(String nativeEndTarget) {
        if (!"HOME".equals(nativeEndTarget) && !"RECENTS".equals(nativeEndTarget)) {
            return Result.NATIVE_TARGET;
        }
        return distanceResult();
    }

    boolean needsThresholdFeedback() {
        return !thresholdFeedbackRequested && distanceResult() == Result.CANDIDATE;
    }

    void requestThresholdFeedback() {
        thresholdFeedbackRequested = true;
    }

    private Result distanceResult() {
        return progress >= THRESHOLD ? Result.CANDIDATE : Result.BELOW_THRESHOLD;
    }

    String diagnosticProgress() {
        return String.format(Locale.ROOT, " up=%.3f", progress);
    }
}
