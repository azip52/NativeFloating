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

/** A small, non-focusable control window aligned with the owned freeform task. */
final class FreeformControls {
    static final String OVERLAY_PERMISSION = "android.permission.SYSTEM_APPLICATION_OVERLAY";
    private static final int SAFE_INSETS = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();

    private final WindowManager windows;
    private final WindowManager.LayoutParams params;
    private final View button;
    private final Rect lastBounds = new Rect();
    private boolean attached;

    FreeformControls(Context launcher, Runnable maximize) {
        DisplayManager displays = launcher.getSystemService(DisplayManager.class);
        Display display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            throw new IllegalStateException("Default display is unavailable");
        }
        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        Context windowContext = launcher.createWindowContext(display, type, null);
        windows = windowContext.getSystemService(WindowManager.class);
        int size = Math.round(48 * windowContext.getResources().getDisplayMetrics().density);
        params = new WindowManager.LayoutParams(size, size, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.setFitInsetsTypes(0);
        params.setTitle("NativeFloating maximize");

        button = new MaximizeButton(windowContext);
        button.setContentDescription("恢复全屏");
        button.setOnClickListener(view -> maximize.run());
        button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    boolean show(Rect taskBounds) {
        if (attached && lastBounds.equals(taskBounds)) {
            return false;
        }
        WindowMetrics metrics = windows.getMaximumWindowMetrics();
        Rect safe = new Rect(metrics.getBounds());
        Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(SAFE_INSETS);
        safe.inset(insets.left, insets.top, insets.right, insets.bottom);
        if (safe.width() < params.width || safe.height() < params.height) {
            hide();
            return false;
        }

        params.x = Math.max(safe.left, Math.min(taskBounds.left, safe.right - params.width));
        params.y = Math.max(safe.top, Math.min(taskBounds.top - params.height, safe.bottom - params.height));
        boolean newlyAttached = !attached;
        if (attached) {
            windows.updateViewLayout(button, params);
        } else {
            windows.addView(button, params);
            attached = true;
        }
        lastBounds.set(taskBounds);
        return newlyAttached;
    }

    void hide() {
        if (attached) {
            attached = false;
            lastBounds.setEmpty();
            try {
                windows.removeViewImmediate(button);
            } catch (IllegalArgumentException alreadyDetached) {
                // The system may have removed the window during a display change.
            }
        }
    }

    private static final class MaximizeButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        MaximizeButton(Context context) {
            super(context);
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
            canvas.drawLines(new float[]{
                    15, 22, 15, 15, 15, 15, 22, 15,
                    26, 15, 33, 15, 33, 15, 33, 22,
                    33, 26, 33, 33, 33, 33, 26, 33,
                    22, 33, 15, 33, 15, 33, 15, 26
            }, paint);
            canvas.restore();
        }
    }
}
