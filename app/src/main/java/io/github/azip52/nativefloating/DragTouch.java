package io.github.azip52.nativefloating;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** Distinguishes a tap from a single-finger drag using display coordinates. */
final class DragTouch implements View.OnTouchListener {
    interface Callbacks {
        boolean start();
        void move(int dx, int dy);
        void finish(int dx, int dy, boolean cancelled);
    }

    private final int slop;
    private final Callbacks callbacks;
    private float downX;
    private float downY;
    private boolean active;
    private boolean moved;
    private boolean dragging;

    DragTouch(View view, Callbacks callbacks) {
        slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        this.callbacks = callbacks;
    }

    @Override
    public boolean onTouch(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                cancel(view);
                downX = event.getRawX();
                downY = event.getRawY();
                active = true;
                view.setPressed(true);
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!active) {
                    return true;
                }
                int dx = Math.round(event.getRawX() - downX);
                int dy = Math.round(event.getRawY() - downY);
                if (!moved && Math.hypot(dx, dy) > slop) {
                    moved = true;
                    view.setPressed(false);
                    dragging = callbacks.start();
                }
                if (dragging) {
                    callbacks.move(dx, dy);
                }
            }
            case MotionEvent.ACTION_UP -> {
                boolean click = active && !moved
                        && Math.hypot(event.getRawX() - downX, event.getRawY() - downY) <= slop;
                boolean finish = dragging;
                clear(view);
                if (finish) {
                    callbacks.finish(Math.round(event.getRawX() - downX),
                            Math.round(event.getRawY() - downY), false);
                } else if (click) {
                    view.performClick();
                }
            }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancel(view);
            default -> { }
        }
        return true;
    }

    void cancel(View view) {
        boolean finish = dragging;
        clear(view);
        if (finish) {
            callbacks.finish(0, 0, true);
        }
    }

    private void clear(View view) {
        active = false;
        moved = false;
        dragging = false;
        view.setPressed(false);
    }
}
