package io.github.azip52.nativefloating;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.function.Consumer;

import io.github.azip52.nativefloating.OverviewSwipe.Edge;
import io.github.azip52.nativefloating.OverviewSwipe.Phase;
import io.github.azip52.nativefloating.OverviewSwipe.Screen;

/** A non-interactive decoration on the launcher's own root. Never changes task layout or live surfaces. */
final class OverviewGuide extends View implements ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
    record Binding(Field panel, Class<?> card, Method byId, Method running, Method actions, Method clear,
            Method getAlpha, Method setAlpha) {
        static Binding resolve(ClassLoader loader, Class<?> handler) throws ReflectiveOperationException {
            Class<?> recents = loader.loadClass("com.android.quickstep.views.RecentsView");
            Field panel = handler.getDeclaredField("mRecentsView");
            panel.setAccessible(true);
            return new Binding(panel, loader.loadClass("com.android.quickstep.views.TaskView"),
                    recents.getMethod("getTaskViewByTaskId", int.class), recents.getMethod("getRunningTaskView"),
                    recents.getMethod("getActionsView"), recents.getMethod("getClearAllButton"),
                    View.class.getMethod("getTransitionAlpha"), View.class.getMethod("setTransitionAlpha", float.class));
        }
    }

    private final ViewGroup recents;
    private final ViewGroup root;
    private final Binding views;
    private final Screen screen;
    private final int taskId;
    private final Consumer<String> log;
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint();
    private final IdentityHashMap<View, Float> masked = new IdentityHashMap<>();
    private final ValueAnimator fade = ValueAnimator.ofFloat(0f, 1f);
    private Phase phase = Phase.HIDDEN;
    private float amount;
    private boolean focused;
    private boolean closed;

    OverviewGuide(ViewGroup recents, Binding views, Screen screen, int taskId, Consumer<String> log) {
        super(recents.getContext());
        this.recents = recents;
        root = (ViewGroup) recents.getRootView();
        this.views = views;
        this.screen = screen;
        this.taskId = taskId;
        this.log = log;
        float density = getResources().getDisplayMetrics().density;
        text.setColor(Color.WHITE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(16f * density);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setShadowLayer(4f * density, 0, density, 0x99000000);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        fade.setDuration(90);
        fade.addUpdateListener(a -> {
            amount = (Float) a.getAnimatedValue();
            invalidate();
        });
        layout(0, 0, root.getWidth(), root.getHeight());
        root.getOverlay().add(this);
        root.getViewTreeObserver().addOnPreDrawListener(this);
        recents.addOnAttachStateChangeListener(this);
    }

    void show(Phase next) {
        if (closed || next == phase) return;
        phase = next;
        boolean focus = next == Phase.GUIDE || next == Phase.READY;
        if (focused != focus) {
            focused = focus;
            fade.cancel();
            fade.setFloatValues(amount, focus ? 1f : 0f);
            fade.start();
        }
        log.accept("OVERVIEW_GUIDE phase=" + phase + " task=" + taskId);
        invalidate();
    }

    // Keep siblings suppressed through a successful Home handoff, without leaving a hint on screen.
    void released() {
        phase = Phase.HIDDEN;
        invalidate();
    }

    @Override public boolean onPreDraw() {
        if (closed) return true;
        try {
            if (root.getWidth() != getWidth() || root.getHeight() != getHeight()
                    || root.getDisplay() == null || root.getDisplay().getRotation() != screen.rotation()) {
                close();
                return true;
            }
            if (amount <= 0f) {
                restore();
                return true;
            }
            // Card recycling and asynchronous model loads can change the children during a hold.
            View current = (View) views.byId.invoke(recents, taskId);
            if (current == null) current = (View) views.running.invoke(recents);
            if (current == null) {
                restore();
                return true;
            }
            restoreOne(current);
            for (int i = 0; i < recents.getChildCount(); ++i) {
                View child = recents.getChildAt(i);
                if (child != current && views.card.isInstance(child)) mask(child);
            }
            mask((View) views.actions.invoke(recents));
            mask((View) views.clear.invoke(recents));
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("OVERVIEW_GUIDE_DRAW_FAILED " + failure);
            close();
        }
        return true;
    }

    // Launcher owns alpha, including TaskView's MultiValueAlpha. Use the independent transition channel.
    private void mask(View view) throws ReflectiveOperationException {
        if (view == null) return;
        Float original = masked.get(view);
        if (original == null) {
            original = (Float) views.getAlpha.invoke(view);
            masked.put(view, original);
        }
        float target = original * (1f - amount);
        if ((Float) views.getAlpha.invoke(view) != target) views.setAlpha.invoke(view, target);
    }

    private void restoreOne(View view) {
        Float alpha = masked.remove(view);
        if (alpha == null) return;
        try {
            views.setAlpha.invoke(view, alpha);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("OVERVIEW_GUIDE_RESTORE_FAILED " + failure);
        }
    }

    private void restore() {
        if (!masked.isEmpty()) {
            for (View view : masked.keySet().toArray(new View[0])) restoreOne(view);
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        fade.cancel();
        restore();
        recents.removeOnAttachStateChangeListener(this);
        ViewTreeObserver observer = root.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        root.getOverlay().remove(this);
    }

    @Override public void onViewAttachedToWindow(View view) {}
    @Override public void onViewDetachedFromWindow(View view) { close(); }

    @Override protected void onDraw(Canvas canvas) {
        if (phase == Phase.HIDDEN || phase == Phase.NATIVE || closed) return;
        float width = getWidth();
        float height = getHeight();
        float cx = width / 2f;
        float cy = height * .105f;
        if (amount > 0f) {
            shade.setColor(Color.BLACK);
            shade.setAlpha(Math.round((phase == Phase.READY ? 128 : 56) * amount));
            if (screen.edge() == Edge.BOTTOM) {
                canvas.drawRect(0, 0, width, screen.boundary() * height / screen.height(), shade);
            } else {
                float span = screen.boundary() * width / screen.width();
                float left = screen.edge() == Edge.LEFT ? width - span : 0;
                canvas.drawRect(left, 0, left + span, height, shade);
                cx = left + span / 2f;
                cy = height / 2f;
            }
        }
        String label = phase == Phase.HINT ? "继续上滑开启浮窗"
                : phase == Phase.READY ? "松开开启浮窗" : "拖动到此处开启浮窗";
        WindowInsets insets = root.getRootWindowInsets();
        if (insets != null) {
            int top = insets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout()).top;
            cy = Math.max(cy, top + text.getTextSize());
        }
        canvas.drawText(label, cx, cy - (text.ascent() + text.descent()) / 2f, text);
    }
}
