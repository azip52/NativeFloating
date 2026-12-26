package io.github.azip52.nativefloating;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.hardware.input.InputManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.function.Consumer;

import io.github.azip52.nativefloating.OverviewSwipe.Edge;
import io.github.azip52.nativefloating.OverviewSwipe.Phase;
import io.github.azip52.nativefloating.OverviewSwipe.Screen;

/** The live app surface sits above Launcher. Keep the shade behind it and only the text in front. */
final class OverviewGuide extends View implements ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
    record Binding(Field panel, Field paused, Class<?> card, Method byId, Method running, Method actions, Method clear,
            Method getAlpha, Method setAlpha) {
        static Binding resolve(ClassLoader loader, Class<?> handler) throws ReflectiveOperationException {
            Class<?> recents = loader.loadClass("com.android.quickstep.views.RecentsView");
            Field panel = handler.getDeclaredField("mRecentsView");
            panel.setAccessible(true);
            Field paused = null;
            try {
                paused = handler.getDeclaredField("mHasMotionEverBeenPaused");
                paused.setAccessible(true);
            } catch (NoSuchFieldException ignored) {
                // On a different Launcher build a continuous drag still reveals the hint.
            }
            return new Binding(panel, paused, loader.loadClass("com.android.quickstep.views.TaskView"),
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
    private final Hint hint;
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
        hint = new Hint(getContext().getApplicationContext().createWindowContext(root.getDisplay(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null), screen);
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
        hint.showPhase(phase);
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
        hint.hideHint();
        invalidate();
    }

    @Override public boolean onPreDraw() {
        if (closed) return true;
        try {
            if (root.getWidth() != getWidth() || root.getHeight() != getHeight() || root.getDisplay() == null) {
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
        hint.hideHint();
        restore();
        recents.removeOnAttachStateChangeListener(this);
        ViewTreeObserver observer = root.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        root.getOverlay().remove(this);
    }

    @Override public void onViewAttachedToWindow(View view) {}
    @Override public void onViewDetachedFromWindow(View view) { close(); }

    @Override protected void onDraw(Canvas canvas) {
        if (phase == Phase.HIDDEN || closed || amount <= 0f || root.getDisplay() == null) return;
        int turns = screen.turnsToRoot(getWidth(), getHeight(), root.getDisplay().getRotation());
        float width = screen.width();
        float height = screen.height();
        int saved = canvas.save();
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.rotate(90f * turns);
        canvas.scale((turns % 2 == 0 ? getWidth() : getHeight()) / width,
                (turns % 2 == 0 ? getHeight() : getWidth()) / height);
        canvas.translate(-width / 2f, -height / 2f);
        shade.setColor(Color.BLACK);
        shade.setAlpha(Math.round((phase == Phase.READY ? 128 : 56) * amount));
        if (screen.edge() == Edge.BOTTOM) {
            canvas.drawRect(0, 0, width, screen.boundary(), shade);
        } else {
            float left = screen.edge() == Edge.LEFT ? width - screen.boundary() : 0;
            canvas.drawRect(left, 0, left + screen.boundary(), height, shade);
        }
        canvas.restoreToCount(saved);
    }

    private static final class Hint extends View {
        private static final String CONTINUE = "继续上滑开启浮窗";
        private static final String DRAG = "拖动到此处开启浮窗";
        private static final String RELEASE = "松开开启浮窗";
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint contrast = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Screen screen;
        private final WindowManager windows;
        private final WindowManager.LayoutParams layout;
        private final int top;
        private String label;
        private boolean attached;

        Hint(Context context, Screen screen) {
            super(context);
            this.screen = screen;
            windows = context.getSystemService(WindowManager.class);
            float density = getResources().getDisplayMetrics().density;
            text.setColor(Color.WHITE);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(Math.min(16f * density, screen.width() / 12f));
            text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            text.setShadowLayer(3f * density, 0, density, 0xaa000000);
            contrast.setColor(0xbf111318);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            int width = (int) Math.ceil(text.measureText(DRAG) + 24 * density);
            int height = Math.round(text.getTextSize() + 16 * density);
            layout = new WindowManager.LayoutParams(width, height,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
            layout.gravity = Gravity.TOP | Gravity.LEFT;
            layout.setFitInsetsTypes(0);
            layout.setTitle("NativeFloating overview hint");
            layout.alpha = context.getSystemService(InputManager.class).getMaximumObscuringOpacityForTouch();
            layout.windowAnimations = 0;
            layout.setCanPlayMoveAnimation(false);
            int inset = windows.getMaximumWindowMetrics().getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout()).top;
            top = Math.max(inset + Math.round(5 * density), Math.round(screen.height() * .07f) - height / 2);
        }

        void showPhase(Phase phase) {
            label = phase == Phase.HINT ? CONTINUE : phase == Phase.READY ? RELEASE : DRAG;
            boolean side = screen.edge() != Edge.BOTTOM && phase != Phase.HINT;
            float cx = !side ? screen.width() / 2f : screen.edge() == Edge.LEFT
                    ? screen.width() - screen.boundary() / 2 : screen.boundary() / 2;
            int x = Math.round(cx - layout.width / 2f);
            int y = side ? (screen.height() - layout.height) / 2 : top;
            boolean moved = x != layout.x || y != layout.y;
            layout.x = x;
            layout.y = y;
            if (!attached) {
                windows.addView(this, layout);
                attached = true;
            } else if (moved) {
                windows.updateViewLayout(this, layout);
            }
            invalidate();
        }

        void hideHint() {
            if (!attached) return;
            attached = false;
            try {
                windows.removeViewImmediate(this);
            } catch (IllegalArgumentException detached) {
                // The display or window token was already removed. Still restore the task cards.
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            float x = getWidth() / 2f;
            float y = getHeight() / 2f;
            float halfWidth = text.measureText(label) / 2f + text.getTextSize() * .66f;
            canvas.drawRoundRect(x - halfWidth, 0, x + halfWidth, getHeight(), y, y, contrast);
            canvas.drawText(label, x, y - (text.ascent() + text.descent()) / 2f, text);
        }
    }
}
