package io.github.azip52.nativefloating;

import android.graphics.Rect;

import io.github.azip52.nativefloating.FreeformTask.Request;

/** Relative drag geometry is anchored at DOWN and independent of the last presented frame. */
final class WindowDrag {
    enum Drag { MOVE, LEFT, RIGHT }
    final Request request;
    final Rect origin;
    final Rect safe;
    final Rect pending;
    final Drag kind;
    final int portraitWidth;
    long expiresAt; // Bound retries while Shell owns the surface during a drag.
    boolean released;

    WindowDrag(Request request, Rect origin, Rect safe, Drag kind, int portraitWidth) {
        this.request = request;
        this.origin = origin;
        this.safe = safe;
        this.kind = kind;
        this.portraitWidth = portraitWidth;
        pending = new Rect(origin);
    }

    void move(int dx, int dy) {
        if (kind != Drag.MOVE) {
            Rect logical = request.originalBounds();
            boolean leftCorner = kind == Drag.LEFT;
            int availableWidth = leftCorner ? origin.right - safe.left : safe.right - origin.left;
            int width = DragPlacement.resizeFromCorner(origin.width(), logical.width(), logical.height(),
                    leftCorner ? -dx : dx, dy, portraitWidth, availableWidth, safe.bottom - origin.top);
            int height = Math.round((float) width * logical.height() / logical.width());
            int left = leftCorner ? origin.right - width : origin.left;
            pending.set(left, origin.top, left + width, origin.top + height);
            return;
        }
        int left = DragPlacement.clamp(origin.left + dx, safe.left, safe.right - origin.width());
        int top = DragPlacement.clamp(origin.top + dy, safe.top, safe.bottom - origin.height());
        pending.set(origin);
        pending.offsetTo(left, top);
    }
}
