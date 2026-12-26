package io.github.azip52.nativefloating;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.Gravity;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.ImageButton;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Separate overlays let minimized apps move independently and keep the space between them touchable. */
final class FreeformDock {
    static final class Position {
        private boolean left;
        private float verticalFraction = Float.NaN;
    }

    record Entry(int taskId, String packageName, Position position) {}

    private final Context context;
    private final Display display;
    private final WindowManager windows;
    private final LinkedHashMap<Integer, Icon> icons = new LinkedHashMap<>();
    private final Rect safe = new Rect();
    private final int iconSize;
    private final int gap;
    private final IntConsumer restore;
    private final Consumer<String> log;
    private List<Entry> displayed = List.of();
    private int rotation = -1;
    private Icon dragging;

    FreeformDock(Context launcher, IntConsumer restore, Consumer<String> log) {
        DisplayManager displays = launcher.getSystemService(DisplayManager.class);
        display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            throw new IllegalStateException("Default display is unavailable");
        }
        this.restore = restore;
        this.log = log;
        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        context = launcher.createWindowContext(display, type, null);
        windows = context.getSystemService(WindowManager.class);
        float density = context.getResources().getDisplayMetrics().density;
        iconSize = Math.round(48 * density);
        gap = Math.round(6 * density);
    }

    private WindowManager.LayoutParams iconParams() {
        var params = new WindowManager.LayoutParams(iconSize, iconSize,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.setFitInsetsTypes(0);
        params.setTitle("NativeFloating minimized app");
        return params;
    }

    void show(List<Entry> entries) {
        if (entries.isEmpty()) {
            hide();
            return;
        }
        WindowMetrics metrics = windows.getMaximumWindowMetrics();
        Rect currentSafe = new Rect(metrics.getBounds());
        Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        currentSafe.inset(insets.left, insets.top, insets.right, insets.bottom);
        int currentRotation = display.getRotation();
        if (rotation == currentRotation && safe.equals(currentSafe) && displayed.equals(entries)) {
            return;
        }
        int height = entries.size() * iconSize + (entries.size() - 1) * gap;
        if (currentSafe.width() < iconSize || currentSafe.height() < height) {
            hide();
            return;
        }

        cancelDrag();
        var iterator = icons.values().iterator();
        while (iterator.hasNext()) {
            Icon icon = iterator.next();
            if (!entries.contains(icon.entry)) {
                icon.detach();
                iterator.remove();
            }
        }

        safe.set(currentSafe);
        var placed = new LinkedHashMap<Integer, Icon>();
        // Reserve previously selected positions before assigning a first-time icon its spot.
        for (Entry entry : entries) {
            if (!Float.isNaN(entry.position.verticalFraction)) {
                place(entry, placed);
            }
        }
        for (Entry entry : entries) {
            if (!placed.containsKey(entry.taskId)) {
                place(entry, placed);
            }
        }
        displayed = List.copyOf(entries);
        rotation = currentRotation;
    }

    private void place(Entry entry, LinkedHashMap<Integer, Icon> placed) {
        Icon icon = icons.computeIfAbsent(entry.taskId, id -> new Icon(entry));
        Position position = entry.position;
        int preferred = Float.isNaN(position.verticalFraction) ? safe.top + iconSize
                : safe.top + Math.round(position.verticalFraction * (safe.height() - iconSize));
        int y = findSlot(icon, position.left, preferred, placed.values());
        if (y < 0) {
            // Fill sequentially if the existing preferences left only unusable gaps.
            y = compactSide(position.left, placed.values());
        }
        icon.show(edge(position.left), y);
        if (Float.isNaN(position.verticalFraction)) {
            position.verticalFraction = fraction(y);
        }
        placed.put(entry.taskId, icon);
    }

    private int edge(boolean left) {
        return left ? safe.left : safe.right - iconSize;
    }

    private int findSlot(Icon ignored, boolean left, int preferred, Collection<Icon> neighbors) {
        int[] occupied = neighbors.stream()
                .filter(icon -> icon != ignored && icon.entry.position.left == left)
                .mapToInt(icon -> icon.params.y)
                .toArray();
        return DragPlacement.nearestSlot(preferred, safe.top, safe.bottom - iconSize,
                iconSize + gap, occupied);
    }

    private int compactSide(boolean left, Collection<Icon> neighbors) {
        int y = safe.top;
        for (Icon neighbor : neighbors) {
            if (neighbor.entry.position.left == left) {
                neighbor.show(edge(left), y);
                y += iconSize + gap;
            }
        }
        return y;
    }

    private float fraction(int y) {
        return (float) (y - safe.top) / Math.max(1, safe.height() - iconSize);
    }

    private ImageButton button(Entry entry) {
        ImageButton button = new ImageButton(context);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xff252b38);
        background.setCornerRadius(iconSize * 0.25f);
        button.setBackground(background);
        button.setSystemGestureExclusionRects(List.of(new Rect(0, 0, iconSize, iconSize)));
        button.setPadding(gap, gap, gap, gap);
        button.setScaleType(ImageButton.ScaleType.FIT_CENTER);
        String label = entry.packageName;
        PackageManager packages = context.getPackageManager();
        try {
            var info = packages.getApplicationInfo(entry.packageName, 0);
            button.setImageDrawable(packages.getApplicationIcon(info));
            label = packages.getApplicationLabel(info).toString();
        } catch (PackageManager.NameNotFoundException unavailable) {
            button.setImageResource(android.R.drawable.sym_def_app_icon);
        }
        button.setContentDescription("恢复浮窗：" + label);
        button.setOnClickListener(view -> restore.accept(entry.taskId));
        return button;
    }

    void hide() {
        cancelDrag();
        for (Icon icon : icons.values()) {
            icon.detach();
        }
        icons.clear();
        displayed = List.of();
    }

    private void cancelDrag() {
        if (dragging != null) {
            dragging.touch.cancel(dragging.button);
        }
    }

    private final class Icon implements DragTouch.Callbacks {
        private final Entry entry;
        private final ImageButton button;
        private final WindowManager.LayoutParams params = iconParams();
        private final DragTouch touch;
        private boolean attached;
        private int startX;
        private int startY;

        Icon(Entry entry) {
            this.entry = entry;
            button = button(entry);
            touch = new DragTouch(button, this);
            button.setOnTouchListener(touch);
        }

        void show(int x, int y) {
            if (attached && params.x == x && params.y == y) {
                return;
            }
            params.x = x;
            params.y = y;
            if (attached) {
                windows.updateViewLayout(button, params);
            } else {
                windows.addView(button, params);
                attached = true;
            }
        }

        void detach() {
            touch.cancel(button);
            if (attached) {
                attached = false;
                try {
                    windows.removeViewImmediate(button);
                } catch (IllegalArgumentException alreadyDetached) {
                    // The system may have removed the window during a display change.
                }
            }
        }

        @Override
        public boolean start() {
            if (!attached || dragging != null) {
                return false;
            }
            startX = params.x;
            startY = params.y;
            dragging = this;
            return true;
        }

        @Override
        public void move(int dx, int dy) {
            if (dragging == this) {
                show(DragPlacement.clamp(startX + dx, safe.left, safe.right - iconSize),
                        DragPlacement.clamp(startY + dy, safe.top, safe.bottom - iconSize));
            }
        }

        @Override
        public void finish(int dx, int dy, boolean cancelled) {
            if (dragging != this) {
                return;
            }
            dragging = null;
            if (cancelled) {
                show(startX, startY);
                return;
            }
            boolean left = startX + dx + iconSize / 2 < safe.centerX();
            int y = findSlot(this, left, startY + dy, icons.values());
            if (y < 0) {
                show(startX, startY);
                return;
            }
            show(edge(left), y);
            entry.position.left = left;
            entry.position.verticalFraction = fraction(y);
            log.accept("FREEFORM_DOCK_MOVED task=" + entry.taskId
                    + " edge=" + (left ? "left" : "right") + " y=" + y);
        }
    }
}
