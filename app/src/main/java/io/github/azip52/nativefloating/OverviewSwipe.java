package io.github.azip52.nativefloating;

import java.util.Locale;

/** Classifies one continuous native gesture from its normalized navigation-axis samples. */
final class OverviewSwipe {
    enum Result {
        NATIVE_TARGET, NO_OVERVIEW, BELOW_THRESHOLD, NOT_CONTINUED, CANDIDATE
    }

    private static final float THRESHOLD = 0.25f;
    // Ensures a pause and release at the same location cannot count as a continued swipe.
    private static final float CONTINUATION = 0.005f;

    private float progress;
    private float overviewProgress = Float.NaN;
    private boolean thresholdFeedbackRequested;

    void observe(float upwardDisplacement, int axisLength, boolean overviewReached) {
        if (!Float.isFinite(upwardDisplacement) || axisLength <= 0) {
            progress = 0f;
            return;
        }
        progress = upwardDisplacement / axisLength;
        if (overviewReached && Float.isNaN(overviewProgress)) {
            overviewProgress = progress;
        }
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
        if (Float.isNaN(overviewProgress)) {
            return Result.NO_OVERVIEW;
        }
        if (progress <= THRESHOLD) {
            return Result.BELOW_THRESHOLD;
        }
        if (progress - overviewProgress < CONTINUATION) {
            return Result.NOT_CONTINUED;
        }
        return Result.CANDIDATE;
    }

    String diagnosticProgress() {
        return String.format(Locale.ROOT, " up=%.3f afterOverview=%.3f", progress, progress - overviewProgress);
    }
}
