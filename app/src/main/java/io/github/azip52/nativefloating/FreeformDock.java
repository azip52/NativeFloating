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
import android.widget.LinearLayout;

import java.util.List;
import java.util.function.IntConsumer;

/** A narrowly scoped overlay containing only the restore targets for minimized tasks. */
final class FreeformDock {
    record Entry(int taskId, String packageName) {}

    private final Context context;
    private final Display display;
    private final WindowManager windows;
    private final WindowManager.LayoutParams params;
    private final LinearLayout icons;
    private final int iconSize;
    private final int gap;
    private final IntConsumer restore;
    private List<Entry> displayed = List.of();
    private int rotation = -1;
    private boolean attached;

    FreeformDock(Context launcher, IntConsumer restore) {
        DisplayManager displays = launcher.getSystemService(DisplayManager.class);
        display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            throw new IllegalStateException("Default display is unavailable");
        }
        this.restore = restore;
        int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        context = launcher.createWindowContext(display, type, null);
        windows = context.getSystemService(WindowManager.class);
        float density = context.getResources().getDisplayMetrics().density;
        iconSize = Math.round(48 * density);
        gap = Math.round(6 * density);

        params = new WindowManager.LayoutParams(iconSize, iconSize, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.setFitInsetsTypes(0);
        params.setTitle("NativeFloating minimized apps");
        icons = new LinearLayout(context);
        icons.setOrientation(LinearLayout.VERTICAL);
    }

    void show(List<Entry> entries) {
        if (entries.isEmpty()) {
            hide();
            return;
        }
        int currentRotation = display.getRotation();
        if (attached && rotation == currentRotation && displayed.equals(entries)) {
            return;
        }

        WindowMetrics metrics = windows.getMaximumWindowMetrics();
        Rect safe = new Rect(metrics.getBounds());
        Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        safe.inset(insets.left, insets.top, insets.right, insets.bottom);
        int height = entries.size() * iconSize + (entries.size() - 1) * gap;
        if (safe.width() < iconSize || safe.height() < height) {
            hide();
            return;
        }
        if (!displayed.equals(entries)) {
            icons.removeAllViews();
            for (Entry entry : entries) {
                var layout = new LinearLayout.LayoutParams(iconSize, iconSize);
                if (icons.getChildCount() > 0) {
                    layout.topMargin = gap;
                }
                icons.addView(button(entry), layout);
            }
        }
        params.x = safe.right - iconSize;
        params.y = Math.min(safe.top + iconSize, safe.bottom - height);
        params.height = height;
        if (attached) {
            windows.updateViewLayout(icons, params);
        } else {
            windows.addView(icons, params);
            attached = true;
        }
        displayed = List.copyOf(entries);
        rotation = currentRotation;
    }

    private ImageButton button(Entry entry) {
        ImageButton button = new ImageButton(context);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xff252b38);
        background.setCornerRadius(iconSize * 0.25f);
        button.setBackground(background);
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
        if (attached) {
            attached = false;
            try {
                windows.removeViewImmediate(icons);
            } catch (IllegalArgumentException alreadyDetached) {
                // The system may have removed the window during a display change.
            }
        }
    }
}
