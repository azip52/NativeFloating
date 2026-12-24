package io.github.azip52.nativefloating;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.LinearLayout;

/** A small, non-focusable control window aligned with the owned freeform task. */
final class FreeformControls {
    static final String OVERLAY_PERMISSION = "android.permission.SYSTEM_APPLICATION_OVERLAY";
    private static final int SAFE_INSETS = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();

    private final WindowManager windows;
    private final WindowManager.LayoutParams params;
    private final int buttonSize;
    private final LinearLayout toolbar;
    private final DragHandle handle;
    private final DragTouch dragTouch;
    private final ResizeCorner leftCorner;
    private final ResizeCorner rightCorner;
    private final Rect lastBounds = new Rect();
    private final Rect lastSafeBounds = new Rect();
    private boolean attached;

    FreeformControls(Context launcher, Runnable maximize, Runnable minimize, Runnable close,
            DragTouch.Callbacks move, DragTouch.Callbacks resizeLeft, DragTouch.Callbacks resizeRight) {
        DisplayManager displays = launcher.getSystemService(DisplayManager.class);
        Display display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            throw new IllegalStateException("Default display is unavailable");
        }
        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        Context windowContext = launcher.createWindowContext(display, type, null);
        windows = windowContext.getSystemService(WindowManager.class);
        int size = Math.round(48 * windowContext.getResources().getDisplayMetrics().density);
        buttonSize = size;
        params = new WindowManager.LayoutParams(size, size, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.setFitInsetsTypes(0);
        params.setTitle("NativeFloating controls");

        toolbar = new LinearLayout(windowContext);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.addView(button(windowContext, Action.MAXIMIZE, "恢复全屏", maximize), size, size);
        toolbar.addView(button(windowContext, Action.MINIMIZE, "收起浮窗", minimize), size, size);
        handle = new DragHandle(windowContext);
        dragTouch = new DragTouch(handle, move);
        handle.setOnTouchListener(dragTouch);
        toolbar.addView(handle, new LinearLayout.LayoutParams(0, size, 1f));
        toolbar.addView(button(windowContext, Action.CLOSE, "关闭浮窗", close), size, size);
        leftCorner = resizeLeft == null ? null : new ResizeCorner(windowContext, true, resizeLeft);
        rightCorner = resizeRight == null ? null : new ResizeCorner(windowContext, false, resizeRight);
    }

    private static View button(Context context, Action action, String description, Runnable callback) {
        View button = new CaptionButton(context, action);
        button.setContentDescription(description);
        button.setOnClickListener(view -> callback.run());
        button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        return button;
    }

    int height() {
        return params.height;
    }

    boolean isAttached() {
        return attached;
    }

    Rect safeBounds() {
        WindowMetrics metrics = windows.getMaximumWindowMetrics();
        Rect safe = new Rect(metrics.getBounds());
        Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(SAFE_INSETS);
        safe.inset(insets.left, insets.top, insets.right, insets.bottom);
        return safe;
    }

    boolean show(Rect taskBounds) {
        Rect safe = safeBounds();
        if (attached && lastBounds.equals(taskBounds) && lastSafeBounds.equals(safe)) {
            return false;
        }
        if (safe.width() < 3 * buttonSize || safe.height() < buttonSize) {
            hide();
            return false;
        }

        if (leftCorner == null) {
            params.height = buttonSize;
            params.width = Math.min(safe.width(), Math.max(4 * buttonSize, taskBounds.width()));
        } else {
            int displayWidth = windows.getMaximumWindowMetrics().getBounds().width();
            int nominalWidth = Math.max(4 * buttonSize, Math.round(displayWidth * 0.56f));
            params.width = taskBounds.width();
            params.height = DragPlacement.captionHeight(buttonSize, params.width, nominalWidth);
            for (int i = 0; i < toolbar.getChildCount(); i++) {
                View item = toolbar.getChildAt(i);
                var layout = (LinearLayout.LayoutParams) item.getLayoutParams();
                layout.height = params.height;
                if (item != handle) {
                    layout.width = params.height;
                }
                item.setLayoutParams(layout);
            }
        }
        params.x = Math.max(safe.left, Math.min(taskBounds.left, safe.right - params.width));
        params.y = Math.max(safe.top, Math.min(taskBounds.top - params.height, safe.bottom - params.height));
        boolean newlyAttached = !attached;
        if (attached) {
            windows.updateViewLayout(toolbar, params);
        } else {
            windows.addView(toolbar, params);
            attached = true;
        }
        lastBounds.set(taskBounds);
        lastSafeBounds.set(safe);
        if (leftCorner != null) {
            leftCorner.show(taskBounds);
            rightCorner.show(taskBounds);
        }
        return newlyAttached;
    }

    ViewportWire.Chrome[] pose(Rect bounds) {
        float scale = (float) bounds.width() / lastBounds.width();
        int width = Math.round(params.width * scale);
        int height = Math.round(params.height * scale);
        int left = DragPlacement.clamp(bounds.left, lastSafeBounds.left, lastSafeBounds.right - width);
        int top = DragPlacement.clamp(bounds.top - height, lastSafeBounds.top, lastSafeBounds.bottom - height);
        var bar = new ViewportWire.Chrome(toolbar.getWindowToken(),
                new Rect(left, top, left + width, top + height), scale);
        return new ViewportWire.Chrome[]{bar, leftCorner.pose(bounds), rightCorner.pose(bounds)};
    }

    void cancelDrag() {
        dragTouch.cancel(handle);
        if (leftCorner != null) {
            leftCorner.touch.cancel(leftCorner.view);
            rightCorner.touch.cancel(rightCorner.view);
        }
    }

    void hide() {
        cancelDrag();
        if (leftCorner != null) {
            leftCorner.hide();
            rightCorner.hide();
        }
        if (attached) {
            attached = false;
            lastBounds.setEmpty();
            try {
                windows.removeViewImmediate(toolbar);
            } catch (IllegalArgumentException alreadyDetached) {
                // The system may have removed the window during a display change.
            }
        }
    }

    private enum Action { MAXIMIZE, MINIMIZE, CLOSE }

    private final class ResizeCorner {
        final View view;
        final DragTouch touch;
        final WindowManager.LayoutParams layout;
        final boolean left;
        boolean shown;

        ResizeCorner(Context context, boolean left, DragTouch.Callbacks move) {
            this.left = left;
            int size = Math.round(44 * context.getResources().getDisplayMetrics().density);
            layout = new WindowManager.LayoutParams(size, size, params.type, params.flags, params.format);
            layout.gravity = params.gravity;
            layout.setFitInsetsTypes(0);
            layout.setTitle("NativeFloating resize handle");
            view = new View(context) {
                private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

                @Override
                protected void onDraw(Canvas canvas) {
                    float unit = getWidth() / 44f;
                    canvas.save();
                    canvas.scale(unit, unit);
                    if (!left) {
                        canvas.translate(44, 0);
                        canvas.scale(-1, 1);
                    }
                    paint.setColor(0xff252b38);
                    canvas.drawRoundRect(3, 26, 18, 41, 4, 4, paint);
                    paint.setColor(Color.WHITE);
                    paint.setStrokeWidth(1.5f);
                    canvas.drawLine(7, 36, 13, 30, paint);
                    canvas.drawLine(9, 38, 15, 32, paint);
                    canvas.restore();
                }
            };
            view.setContentDescription(left ? "从左下角缩放浮窗" : "从右下角缩放浮窗");
            touch = new DragTouch(view, move);
            view.setOnTouchListener(touch);
        }

        ViewportWire.Chrome pose(Rect bounds) {
            int x = left ? bounds.left : bounds.right - layout.width;
            int y = bounds.bottom - layout.height;
            return new ViewportWire.Chrome(view.getWindowToken(),
                    new Rect(x, y, x + layout.width, y + layout.height), 1f);
        }

        void show(Rect bounds) {
            Rect frame = pose(bounds).frame();
            layout.x = frame.left;
            layout.y = frame.top;
            if (shown) {
                windows.updateViewLayout(view, layout);
            } else {
                windows.addView(view, layout);
                shown = true;
            }
        }

        void hide() {
            if (!shown) {
                return;
            }
            shown = false;
            try {
                windows.removeViewImmediate(view);
            } catch (IllegalArgumentException alreadyDetached) {
                // The display may have disposed the window already.
            }
        }
    }

    private static final class DragHandle extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DragHandle(Context context) {
            super(context);
            setContentDescription("移动浮窗");
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float halfWidth = Math.min(getHeight() * 0.38f, getWidth() * 0.38f);
            float x = getWidth() / 2f;
            float y = getHeight() / 2f;
            float radius = getHeight() / 12f;
            paint.setColor(0xff252b38);
            canvas.drawRoundRect(x - halfWidth - radius, y - 2 * radius,
                    x + halfWidth + radius, y + 2 * radius, 2 * radius, 2 * radius, paint);
            paint.setColor(Color.WHITE);
            canvas.drawRoundRect(x - halfWidth, y - radius / 2,
                    x + halfWidth, y + radius / 2, radius / 2, radius / 2, paint);
        }
    }

    private static final class CaptionButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Action action;

        CaptionButton(Context context, Action action) {
            super(context);
            this.action = action;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float unit = Math.min(getWidth(), getHeight()) / 48f;
            canvas.save();
            canvas.scale(unit, unit);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(isPressed() ? 0xff454d5e : 0xff252b38);
            canvas.drawRoundRect(1f, 1f, 47f, 47f, 13f, 13f, paint);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(2.1f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            switch (action) {
                case MAXIMIZE -> canvas.drawLines(new float[]{
                        15, 22, 15, 15, 15, 15, 22, 15,
                        26, 15, 33, 15, 33, 15, 33, 22,
                        33, 26, 33, 33, 33, 33, 26, 33,
                        22, 33, 15, 33, 15, 33, 15, 26
                }, paint);
                case MINIMIZE -> canvas.drawLine(15, 28, 33, 28, paint);
                case CLOSE -> {
                    canvas.drawLine(16, 16, 32, 32, paint);
                    canvas.drawLine(32, 16, 16, 32, paint);
                }
            }
            canvas.restore();
        }
    }
}
