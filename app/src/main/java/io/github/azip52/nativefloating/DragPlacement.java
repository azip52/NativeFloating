package io.github.azip52.nativefloating;

/** Clamp positions while keeping the object's original size. */
final class DragPlacement {
    private DragPlacement() {}

    static int clamp(int desired, int minimum, int maximum) {
        return Math.max(minimum, Math.min(desired, maximum));
    }

    static int scaledWidth(int startWidth, int logicalWidth, int logicalHeight, int outward, int down,
            int minWidth, int maxWidth) {
        double heightPerWidth = (double) logicalHeight / logicalWidth;
        double projected = (outward + down * heightPerWidth) / (1 + heightPerWidth * heightPerWidth);
        return clamp(startWidth + (int) Math.round(projected), Math.min(minWidth, maxWidth), maxWidth);
    }

    static int fittingWidth(int requestedWidth, int logicalWidth, int logicalHeight,
            int availableWidth, int availableHeight) {
        int widthAtHeight = (int) ((long) availableHeight * logicalWidth / logicalHeight);
        return Math.min(logicalWidth, Math.min(requestedWidth, Math.min(availableWidth, widthAtHeight)));
    }

    record CaptionHandle(int offset, boolean belowButtons) {}

    static CaptionHandle captionHandle(int windowWidth, int buttonWidth, int gap, int margin, int handleWidth) {
        int firstFree = margin + 2 * (buttonWidth + gap);
        int lastFree = windowWidth - margin - buttonWidth - gap - handleWidth;
        int center = (windowWidth - handleWidth) / 2;
        if (lastFree < firstFree) {
            return new CaptionHandle(Math.max(0, center), true);
        }
        return new CaptionHandle(clamp(center, firstFree, lastFree), false);
    }

    static int nearestSlot(int desired, int minimum, int maximum, int spacing, int[] occupied) {
        int preferred = clamp(desired, minimum, maximum);
        if (available(preferred, spacing, occupied)) {
            return preferred;
        }
        int best = -1;
        for (int current : occupied) {
            best = choose(best, current - spacing, preferred, minimum, maximum, spacing, occupied);
            best = choose(best, current + spacing, preferred, minimum, maximum, spacing, occupied);
        }
        return best;
    }

    private static int choose(int best, int candidate, int preferred, int minimum, int maximum,
            int spacing, int[] occupied) {
        if (candidate >= minimum && candidate <= maximum && available(candidate, spacing, occupied)
                && (best < 0 || Math.abs(candidate - preferred) < Math.abs(best - preferred))) {
            return candidate;
        }
        return best;
    }

    private static boolean available(int candidate, int spacing, int[] occupied) {
        for (int current : occupied) {
            if (Math.abs(candidate - current) < spacing) {
                return false;
            }
        }
        return true;
    }
}
