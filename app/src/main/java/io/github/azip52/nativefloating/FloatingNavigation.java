package io.github.azip52.nativefloating;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Consumer;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.error.HookFailedError;

/** Owns vertical navigation swipes that begin while a managed floating task has focus. */
final class FloatingNavigation {
    private static final long MAX_SWIPE_START_MS = 400;
    private static final long ANIMATION_TIMEOUT_MS = 2_000;
    private static final long ANIMATION_POLL_MS = 32;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Targets targets;
    private final FreeformTask freeform;
    private final Consumer<String> log;
    // Quickstep dispatches input on the launcher main thread.
    private Gesture gesture;
    private long lastDownTime;

    private FloatingNavigation(Targets targets, FreeformTask freeform, Consumer<String> log) {
        this.targets = targets;
        this.freeform = freeform;
        this.log = log;
    }

    static void install(XposedModule module, ClassLoader loader, FreeformTask freeform, Consumer<String> log) {
        try {
            Targets targets = Targets.resolve(loader);
            var navigation = new FloatingNavigation(targets, freeform, log);
            module.hook(targets.onInput).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(navigation::onInput);
            log.accept("FLOATING_NAVIGATION_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError | HookFailedError failure) {
            log.accept("FLOATING_NAVIGATION_UNAVAILABLE " + failure);
        }
    }

    private Object onInput(XposedInterface.Chain chain) throws Throwable {
        if (!(chain.getArg(0) instanceof MotionEvent event)) {
            return chain.proceed();
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            gesture = null;
            lastDownTime = event.getDownTime();
            float x = event.getRawX();
            float y = event.getRawY();
            Object result = chain.proceed();
            // Quickstep identifies the active swipe region while processing the down event.
            gesture = begin(chain.getThisObject(), event, x, y);
            return result;
        }
        Gesture current = gesture;
        if (current == null || current.handler != chain.getThisObject()
                || current.downTime != event.getDownTime()) {
            return chain.proceed();
        }
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            gesture = null;
            if (!current.claimed) {
                return chain.proceed();
            }
            if (action == MotionEvent.ACTION_UP && !current.multitouch) {
                var result = current.swipe.release(event.getRawX(), event.getRawY(), event.getEventTime());
                log.accept("FLOATING_NAVIGATION_RELEASE task=" + current.request.taskId() + " action=" + result);
                if (result == FloatingSwipe.Action.DOCK) {
                    dockAfterNativeGesture(current, SystemClock.uptimeMillis() + ANIMATION_TIMEOUT_MS);
                } else if (result == FloatingSwipe.Action.SHRINK) {
                    freeform.shrinkForHome(current.request);
                }
            }
            return null;
        }
        if (event.getPointerCount() != 1 || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (current.claimed) {
                current.multitouch = true;
                return null;
            }
            gesture = null;
            return chain.proceed();
        }
        if (action == MotionEvent.ACTION_MOVE && !current.multitouch) {
            return onMove(chain, current, event);
        }
        return current.claimed ? null : chain.proceed();
    }

    private Object onMove(XposedInterface.Chain chain, Gesture current, MotionEvent event) throws Throwable {
        if (!current.claimed) {
            var direction = current.swipe.direction(event.getRawX(), event.getRawY());
            if (direction == FloatingSwipe.Direction.NATIVE
                    || event.getEventTime() - current.downTime >= Math.min(MAX_SWIPE_START_MS,
                            ViewConfiguration.getLongPressTimeout())
                    || !freeform.canRouteNavigation(current.request)) {
                gesture = null;
                return chain.proceed();
            }
            if (direction == FloatingSwipe.Direction.WAIT) {
                return chain.proceed();
            }
            // Close the original Quickstep stream, including its nav-handle long-press timer.
            MotionEvent cancel = MotionEvent.obtainNoHistory(event);
            try {
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                chain.proceed(new Object[]{cancel});
                current.claimed = true;
            } finally {
                cancel.recycle();
            }
            log.accept("FLOATING_NAVIGATION_CLAIM task=" + current.request.taskId());
        }
        current.swipe.move(event.getRawX(), event.getRawY(), event.getEventTime());
        return null;
    }

    private Gesture begin(Object handler, MotionEvent event, float x, float y) {
        if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) || event.getPointerCount() != 1) {
            return null;
        }
        try {
            if (!targets.isNavigationDown(handler, event)) {
                return null;
            }
            FreeformTask.Request request = freeform.focusedWindow();
            if (request == null || !freeform.canRouteNavigation(request)) {
                return null;
            }
            Object commandHelper = targets.getIfReady.invoke(targets.overviewHelper.get(handler));
            if (commandHelper == null) {
                return null;
            }
            float density = request.launcher().getResources().getDisplayMetrics().density;
            int touchSlop = ViewConfiguration.get(request.launcher()).getScaledTouchSlop();
            var swipe = new FloatingSwipe(x, y, event.getEventTime(),
                    Math.max(touchSlop, 16 * density), 64 * density, 6 * density);
            return new Gesture(handler, request, event.getDownTime(), swipe, commandHelper);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FLOATING_NAVIGATION_DOWN_FAILED " + failure);
            return null;
        }
    }

    private void dockAfterNativeGesture(Gesture current, long deadline) {
        if (current.downTime != lastDownTime) {
            return;
        }
        try {
            // ACTION_CANCEL can animate back to LAST_TASK. Changing its mode mid-animation
            // makes Quickstep relaunch that task after it has already been moved to the dock.
            if (targets.recentsBusy(current.handler)) {
                if (SystemClock.uptimeMillis() < deadline) {
                    main.postDelayed(() -> dockAfterNativeGesture(current, deadline), ANIMATION_POLL_MS);
                } else {
                    log.accept("FLOATING_NAVIGATION_DOCK_TIMEOUT task=" + current.request.taskId());
                }
                return;
            }
            freeform.dockForOverview(current.request, () -> showOverview(current));
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FLOATING_NAVIGATION_DOCK_FAILED " + failure);
        }
    }

    private void showOverview(Gesture current) {
        if (current.downTime != lastDownTime) {
            return;
        }
        try {
            // TOGGLE on an already visible overview can launch its selected card.
            if (targets.visibleRecents.invoke(current.commandHelper, Display.DEFAULT_DISPLAY) == null) {
                targets.addCommand.invoke(current.commandHelper, targets.toggle);
            }
            log.accept("FLOATING_NAVIGATION_OVERVIEW");
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FLOATING_NAVIGATION_OVERVIEW_FAILED " + failure);
        }
    }

    private static final class Gesture {
        final Object handler;
        final FreeformTask.Request request;
        final long downTime;
        final FloatingSwipe swipe;
        final Object commandHelper;
        boolean claimed;
        boolean multitouch;

        Gesture(Object handler, FreeformTask.Request request, long downTime, FloatingSwipe swipe,
                Object commandHelper) {
            this.handler = handler;
            this.request = request;
            this.downTime = downTime;
            this.swipe = swipe;
            this.commandHelper = commandHelper;
        }
    }

    private record Targets(Method onInput, Method displayId, Field rotations, Field deviceStates,
            Method forDisplay, Method isFullyGestural, Method swipeRegion, Field overviewHelper,
            Method getIfReady, Method addCommand, Object toggle, Method visibleRecents,
            Field animations, Method animationRunning, Field animationPending) {
        static Targets resolve(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> handler = loader.loadClass("com.android.quickstep.TouchInteractionHandler");
            Class<?> repository = loader.loadClass("com.android.app.displaylib.PerDisplayRepository");
            Class<?> state = loader.loadClass("com.android.quickstep.RecentsAnimationDeviceState");
            Class<?> rotation = loader.loadClass("com.android.quickstep.RotationTouchHelper");
            Class<?> overview = loader.loadClass("com.android.quickstep.OverviewCommandHelper");
            Class<?> command = loader.loadClass("com.android.quickstep.OverviewCommandHelper$CommandType");
            Class<?> postUnlock = loader.loadClass("com.android.launcher3.util.PostUnlockObject");
            Class<?> animation = loader.loadClass("com.android.quickstep.TaskAnimationManager");
            return new Targets(method(handler, "onInputEvent", InputEvent.class),
                    method(InputEvent.class, "getDisplayId"),
                    field(handler, "mRotationTouchHelperRepository"),
                    field(handler, "mDeviceStateRepository"), method(repository, "get", int.class),
                    method(state, "isFullyGesturalNavMode"),
                    method(rotation, "isInSwipeUpTouchRegion", MotionEvent.class),
                    field(handler, "mOverviewCommandHelper"), method(postUnlock, "getIfReady"),
                    method(overview, "addCommand", command), field(command, "TOGGLE").get(null),
                    method(overview, "getVisibleRecentsView", int.class), field(handler, "mTaskAnimationManagerRepository"),
                    method(animation, "isRecentsAnimationRunning"), field(animation, "mRecentsAnimationStartPending"));
        }

        boolean recentsBusy(Object handler) throws ReflectiveOperationException {
            Object animation = forDisplay.invoke(animations.get(handler), Display.DEFAULT_DISPLAY);
            return animation == null || animationPending.getBoolean(animation)
                    || (Boolean) animationRunning.invoke(animation);
        }

        boolean isNavigationDown(Object handler, MotionEvent event) throws ReflectiveOperationException {
            int display = (Integer) displayId.invoke(event);
            if (display != Display.DEFAULT_DISPLAY) {
                return false;
            }
            Object deviceState = forDisplay.invoke(deviceStates.get(handler), display);
            if (deviceState == null || !(Boolean) isFullyGestural.invoke(deviceState)) {
                return false;
            }
            Object rotation = forDisplay.invoke(rotations.get(handler), display);
            return rotation != null && (Boolean) swipeRegion.invoke(rotation, event);
        }

        private static Method method(Class<?> type, String name, Class<?>... parameters)
                throws NoSuchMethodException {
            Method method = type.getDeclaredMethod(name, parameters);
            method.setAccessible(true);
            return method;
        }

        private static Field field(Class<?> type, String name) throws NoSuchFieldException {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }
    }
}
