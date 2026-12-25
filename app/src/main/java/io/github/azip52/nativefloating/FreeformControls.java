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
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;

import java.util.ArrayList;
import java.util.List;

/** Fixed-size control surfaces positioned from the displayed task frame. */
final class FreeformControls {
    static final String OVERLAY_PERMISSION = "android.permission.SYSTEM_APPLICATION_OVERLAY";
    static final String WINDOW_TITLE = "NativeFloating controls";
    static final int CORNER_RADIUS_DP = 12;
    private static final int HANDLE_LENGTH_DP = 44;
    private static final int HANDLE_BACKGROUND_PX = 2;
    private static final int SAFE_INSETS = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
            | WindowInsets.Type.mandatorySystemGestures();

    private final WindowManager windows;
    private final List<Control> items = new ArrayList<>();
    private final float density;
    private final boolean resizeEnabled;
    private final Rect lastBounds = new Rect();
    private boolean attached;

    FreeformControls(Context launcher, Runnable focus, Runnable maximize, Runnable minimize, Runnable close,
            DragTouch.Callbacks move, DragTouch.Callbacks resizeLeft, DragTouch.Callbacks resizeRight) {
        DisplayManager displays = launcher.getSystemService(DisplayManager.class);
        Display display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            throw new IllegalStateException("Default display is unavailable");
        }
        Context context = launcher.createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                null);
        windows = context.getSystemService(WindowManager.class);
        density = context.getResources().getDisplayMetrics().density;
        resizeEnabled = resizeLeft != null && resizeRight != null;
        items.add(new Control(context, Part.MAXIMIZE, "恢复全屏", maximize, null));
        items.add(new Control(context, Part.MINIMIZE, "收起浮窗", minimize, null));
        items.add(new Control(context, Part.MOVE, "移动浮窗", focus, move));
        items.add(new Control(context, Part.CLOSE, "关闭浮窗", close, null));
        if (resizeEnabled) {
            items.add(new Control(context, Part.LEFT, "从左下角缩放浮窗", focus, resizeLeft));
            items.add(new Control(context, Part.RIGHT, "从右下角缩放浮窗", focus, resizeRight));
        }
    }

    private int px(float dp) {
        return Math.round(dp * density);
    }

    boolean isAttached() {
        return attached;
    }

    Rect safeBounds() {
        Rect safe = safeBounds(windows.getMaximumWindowMetrics());
        if (resizeEnabled) {
            reserveCornerSpace(safe, density);
        }
        return safe;
    }

    static Rect safeBounds(WindowMetrics metrics) {
        Rect safe = new Rect(metrics.getBounds());
        Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(SAFE_INSETS);
        safe.inset(insets.left, insets.top, insets.right, insets.bottom);
        return safe;
    }

    static void reserveCornerSpace(Rect safe, float density) {
        int overhang = DragPlacement.cornerOverhang(density);
        safe.inset(overhang, 0, overhang, overhang);
    }

    boolean show(Rect bounds) {
        if (attached && lastBounds.equals(bounds)) {
            return false;
        }
        boolean newlyAttached = !attached;
        for (Control item : items) {
            item.show(frame(item, bounds));
        }
        lastBounds.set(bounds);
        attached = true;
        return newlyAttached;
    }

    ViewportWire.Chrome[] pose(Rect bounds) {
        var chrome = new ViewportWire.Chrome[items.size()];
        for (int i = 0; i < items.size(); i++) {
            Control item = items.get(i);
            chrome[i] = new ViewportWire.Chrome(item.view.getWindowToken(), frame(item, bounds));
        }
        return chrome;
    }

    private Rect frame(Control item, Rect bounds) {
        int gap = px(2);
        int margin = px(3);
        int button = px(28);
        int x;
        int y = bounds.top + margin;
        switch (item.part) {
            case MAXIMIZE -> x = bounds.left + margin;
            case MINIMIZE -> x = bounds.left + margin + button + gap;
            case CLOSE -> x = bounds.right - margin - button;
            case MOVE -> {
                var handle = DragPlacement.captionHandle(bounds.width(), button, gap, margin, item.layout.width);
                x = bounds.left + handle.offset();
                if (handle.belowButtons()) {
                    y = Math.min(y + button, Math.max(bounds.top, bounds.bottom - item.layout.height));
                }
            }
            case LEFT, RIGHT -> {
                boolean left = item.part == Part.LEFT;
                var target = DragPlacement.cornerTarget(left, left ? bounds.left : bounds.right, bounds.bottom, density);
                x = target.x();
                y = target.y();
            }
            default -> throw new IllegalStateException("Unknown window control");
        }
        return new Rect(x, y, x + item.layout.width, y + item.layout.height);
    }

    void cancelDrag() {
        for (Control item : items) {
            if (item.touch != null) {
                item.touch.cancel(item.view);
            }
        }
    }

    void hide() {
        cancelDrag();
        for (Control item : items) {
            item.hide();
        }
        attached = false;
        lastBounds.setEmpty();
    }

    private enum Part { MAXIMIZE, MINIMIZE, MOVE, CLOSE, LEFT, RIGHT }

    private final class Control {
        final Part part;
        final View view;
        final DragTouch touch;
        final WindowManager.LayoutParams layout;
        boolean shown;

        Control(Context context, Part part, String label, Runnable action, DragTouch.Callbacks drag) {
            this.part = part;
            boolean corner = part == Part.LEFT || part == Part.RIGHT;
            int size = corner ? DragPlacement.cornerSize(density) : px(28);
            int width = part == Part.MOVE ? px(HANDLE_LENGTH_DP + 4) + 2 * HANDLE_BACKGROUND_PX : size;
            layout = new WindowManager.LayoutParams(width, size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            layout.gravity = Gravity.TOP | Gravity.LEFT;
            layout.setFitInsetsTypes(0);
            layout.setTitle(WINDOW_TITLE);

            view = new ControlView(context, part);
            view.setContentDescription(label);
            touch = drag == null ? null : new DragTouch(view, drag);
            if (touch != null) {
                view.setOnTouchListener((target, event) -> {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        action.run();
                    }
                    return touch.onTouch(target, event);
                });
            } else {
                view.setOnClickListener(ignored -> action.run());
            }
        }

        void show(Rect frame) {
            if (shown && layout.x == frame.left && layout.y == frame.top) {
                return;
            }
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
                // The display may have disposed of the control already.
            }
        }
    }

    private final class ControlView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Part part;

        ControlView(Context context, Part part) {
            super(context);
            this.part = part;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (part == Part.MOVE) {
                drawHandle(canvas);
                return;
            }
            canvas.save();
            canvas.scale(density, density);
            if (part == Part.LEFT || part == Part.RIGHT) {
                drawCorner(canvas);
            } else {
                drawButton(canvas);
            }
            canvas.restore();
        }

        private void drawHandle(Canvas canvas) {
            float radius = 1.5f * density;
            float left = (getWidth() - HANDLE_LENGTH_DP * density) / 2f;
            float right = getWidth() - left;
            float top = getHeight() / 2f - radius;
            float bottom = top + 2 * radius;
            int border = HANDLE_BACKGROUND_PX;
            paint.setColor(0xff3f454c);
            canvas.drawRoundRect(left - border, top - border, right + border, bottom + border,
                    radius + border, radius + border, paint);
            paint.setColor(Color.WHITE);
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint);
        }

        private void drawButton(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShadowLayer(1.5f, 0, 1, 0x80000000);
            paint.setColor(isPressed() ? 0xffc4c7cb : 0xffe1e3e6);
            canvas.drawCircle(14, 14, 10, paint);
            paint.clearShadowLayer();
            paint.setColor(0xff3f454c);
            paint.setStrokeWidth(1.6f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            switch (part) {
                case MAXIMIZE -> canvas.drawLines(new float[]{
                        16, 12, 19, 9, 15.5f, 9, 19, 9, 19, 9, 19, 12.5f,
                        12, 16, 9, 19, 9, 15.5f, 9, 19, 9, 19, 12.5f, 19
                }, paint);
                case MINIMIZE -> canvas.drawLine(9, 14, 19, 14, paint);
                case CLOSE -> {
                    canvas.drawLine(10, 10, 18, 18, paint);
                    canvas.drawLine(18, 10, 10, 18, paint);
                }
                default -> { }
            }
        }

        private void drawCorner(Canvas canvas) {
            if (part == Part.RIGHT) {
                canvas.translate(DragPlacement.CORNER_DRAW_DP, 0);
                canvas.scale(-1, 1);
            } else {
                canvas.translate(DragPlacement.CORNER_PADDING_DP, 0);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(2.6f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float center = CORNER_RADIUS_DP + DragPlacement.CORNER_OVERHANG_DP;
            float radius = CORNER_RADIUS_DP + 2;
            float y = DragPlacement.CORNER_DRAW_DP - center;
            canvas.drawArc(center - radius, y - radius, center + radius, y + radius,
                    90, 90, false, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }
}
