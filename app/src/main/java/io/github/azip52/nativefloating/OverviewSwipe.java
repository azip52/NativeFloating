package io.github.azip52.nativefloating;

/** Classifies one continuous native gesture from its normalized navigation-axis samples. */
final class OverviewSwipe {
    enum Result {
        NATIVE_TARGET, NO_OVERVIEW, BELOW_THRESHOLD, NOT_CONTINUED, CANDIDATE
    }

    private static final float THRESHOLD = 1f / 3f;
    // Ensures a pause and release at the same location cannot count as a continued swipe.
    private static final float CONTINUATION = 0.01f;

    private float progress;
    private float overviewProgress = Float.NaN;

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
}
