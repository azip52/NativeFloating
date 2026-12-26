package io.github.azip52.nativefloating;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Region;
import android.widget.FrameLayout;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;

import java.util.ArrayList;
import java.util.List;

/** One buffer for the caption and both corners. Transparent space belongs to the task. */
final class FreeformControls {
    static final String OVERLAY_PERMISSION = "android.permission.SYSTEM_APPLICATION_OVERLAY";
    static final String WINDOW_TITLE = "NativeFloating controls";
    static final int CORNER_RADIUS_DP = 12;
    private static final float ARC_STROKE_DP = 2.6f;
    private static final int HANDLE_LENGTH_DP = 44;
    private static final int HANDLE_BACKGROUND_PX = 2;
    private static final int SAFE_INSETS = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
            | WindowInsets.Type.mandatorySystemGestures();

    private final WindowManager windows;
    private final List<Control> items = new ArrayList<>();
    private final float density;
    private final int handleWidth;
    private final float opacity;
    private final Rect lastBounds = new Rect();
    private final FrameLayout root;
    private final WindowManager.LayoutParams layout;
    private Region hit = new Region();
    private boolean attached;
    private boolean enabled;
    private boolean drawing;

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
        // InputDispatcher checks the whole overlay frame even outside its touchable region.
        // Respect the platform limit so touches on transparent content reach the application.
        opacity = context.getSystemService(InputManager.class).getMaximumObscuringOpacityForTouch();
        density = context.getResources().getDisplayMetrics().density;
        handleWidth = px(HANDLE_LENGTH_DP + 4) + 2 * HANDLE_BACKGROUND_PX;
        root = new FrameLayout(context) {
            @Override protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                updateInput();
            }

            @Override protected void dispatchDraw(Canvas canvas) {
                if (drawing) super.dispatchDraw(canvas);
            }
        };
        root.setMotionEventSplittingEnabled(false);
        layout = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        layout.setFitInsetsTypes(0);
        layout.setTitle(WINDOW_TITLE);
        layout.windowAnimations = 0;
        // A left-corner resize changes x and width together. WM must defer both to the new buffer.
        layout.setCanPlayMoveAnimation(false);
        items.add(new Control(context, Part.MAXIMIZE, "恢复全屏", maximize, null));
        items.add(new Control(context, Part.MINIMIZE, "收起浮窗", minimize, null));
        items.add(new Control(context, Part.MOVE, "移动浮窗", focus, move));
        items.add(new Control(context, Part.CLOSE, "关闭浮窗", close, null));
        items.add(new Control(context, Part.LEFT, "从左下角缩放浮窗", focus, resizeLeft));
        items.add(new Control(context, Part.RIGHT, "从右下角缩放浮窗", focus, resizeRight));
    }

    private int px(float dp) {
        return Math.round(dp * density);
    }

    boolean isAttached() {
        return attached;
    }

    Rect safeBounds() {
        Rect safe = safeBounds(windows.getMaximumWindowMetrics());
        reserveCornerSpace(safe, density);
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

    private Rect outer(Rect bounds) {
        int overhang = DragPlacement.cornerOverhang(density);
        return new Rect(bounds.left - overhang, bounds.top, bounds.right + overhang, bounds.bottom + overhang);
    }

    // Prepare an empty buffer with no input. A posted callback runs after the first relayout.
    void prepare(Rect bounds, Runnable ready) {
        if (attached) return;
        drawing = enabled = false;
        layout.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        layout.alpha = 0;
        place(bounds);
        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                    int oldL, int oldT, int oldR, int oldB) {
                root.removeOnLayoutChangeListener(this);
                root.post(ready);
            }
        });
        windows.addView(root, layout);
        attached = true;
    }

    void retryDraw() { drawing = false; }

    ViewportWire.Chrome pose(Rect bounds) {
        if (!attached || root.getWindowToken() == null) return null;
        boolean redraw = !drawing || bounds.width() != lastBounds.width() || bounds.height() != lastBounds.height();
        return new ViewportWire.Chrome(root.getWindowToken(), outer(bounds), redraw);
    }

    void draw(Rect bounds) {
        drawing = true;
        layout.alpha = opacity;
        place(bounds);
        windows.updateViewLayout(root, layout);
        root.invalidate();
    }

    boolean show(Rect bounds) {
        if (enabled && lastBounds.equals(bounds)) return false;
        boolean first = !enabled;
        drawing = enabled = true;
        layout.alpha = opacity;
        layout.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        place(bounds);
        if (attached) {
            windows.updateViewLayout(root, layout);
        } else {
            windows.addView(root, layout);
            attached = true;
        }
        return first;
    }

    private void updateInput() {
        var surface = root.getRootSurfaceControl();
        if (surface != null) surface.setTouchableRegion(enabled ? new Region(hit) : new Region());
    }

    private void place(Rect bounds) {
        Rect box = outer(bounds);
        layout.x = box.left;
        layout.y = box.top;
        layout.width = box.width();
        layout.height = box.height();
        int offset = DragPlacement.captionOffset(bounds.width(), px(28), px(2), px(3), handleWidth);
        Region region = new Region();
        for (Control item : items) {
            if (!item.visibleAt(offset)) {
                item.view.setVisibility(View.GONE);
                continue;
            }
            Rect f = frame(item, bounds, offset);
            f.offset(-box.left, -box.top);
            item.place(f);
            region.op(f, Region.Op.UNION);
        }
        lastBounds.set(bounds);
        hit = region;
        updateInput();
    }

    private Rect frame(Control item, Rect bounds, int offset) {
        int gap = px(2);
        int margin = px(3);
        int button = px(28);
        int x;
        int y = bounds.top + margin;
        switch (item.part) {
            case MAXIMIZE -> x = bounds.left + margin;
            case MINIMIZE -> x = bounds.left + margin + button + gap;
            case CLOSE -> x = bounds.right - margin - button;
            case MOVE -> x = bounds.left + offset;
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
        if (attached) {
            try {
                windows.removeViewImmediate(root);
            } catch (IllegalArgumentException alreadyDetached) {
                // Display was removed.
            }
        }
        attached = enabled = drawing = false;
        lastBounds.setEmpty();
    }

    private enum Part { MAXIMIZE, MINIMIZE, MOVE, CLOSE, LEFT, RIGHT }

    private final class Control {
        final Part part;
        final View view;
        final DragTouch touch;
        final FrameLayout.LayoutParams layout;

        Control(Context context, Part part, String label, Runnable action, DragTouch.Callbacks drag) {
            this.part = part;
            boolean corner = part == Part.LEFT || part == Part.RIGHT;
            int size = corner ? DragPlacement.cornerSize(density) : px(28);
            int width = part == Part.MOVE ? handleWidth : size;
            layout = new FrameLayout.LayoutParams(width, size, Gravity.TOP | Gravity.LEFT);
            view = new ControlView(context, part);
            root.addView(view, layout);
            if (corner) view.setSystemGestureExclusionRects(List.of(new Rect(0, 0, width, size)));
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

        boolean visibleAt(int offset) {
            return offset >= 0 || part == Part.LEFT || part == Part.RIGHT;
        }

        void place(Rect f) {
            view.setVisibility(View.VISIBLE);
            if (layout.leftMargin == f.left && layout.topMargin == f.top) return;
            layout.leftMargin = f.left;
            layout.topMargin = f.top;
            view.setLayoutParams(layout);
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
            paint.setStrokeWidth(ARC_STROKE_DP);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float center = CORNER_RADIUS_DP + DragPlacement.CORNER_OVERHANG_DP;
            // Put the outside of the white stroke on the task's rounded shadow outline.
            float radius = CORNER_RADIUS_DP - ARC_STROKE_DP / 2f;
            float y = DragPlacement.CORNER_DRAW_DP - center;
            canvas.drawArc(center - radius, y - radius, center + radius, y + radius,
                    90, 90, false, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }
}
