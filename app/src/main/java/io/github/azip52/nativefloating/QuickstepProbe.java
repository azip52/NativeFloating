package io.github.azip52.nativefloating;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.view.Display;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.error.HookFailedError;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Integrates NativeFloating with the native Quickstep gesture and its completion callbacks. */
final class QuickstepProbe {
    private static final VibrationEffect THRESHOLD_PULSE =
            VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE);
    private static final VibrationAttributes TOUCH_FEEDBACK =
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH);

    private final Targets targets;
    private final Consumer<String> log;
    private final FreeformTask freeform;
    private final WeakHashMap<Object, Gesture> gestures = new WeakHashMap<>();
    private final WeakHashMap<Object, FreeformTask.Request> handoffs = new WeakHashMap<>();
    private final WeakHashMap<Object, Navigation> navigation = new WeakHashMap<>();
    private boolean routesHome;
    private boolean routesRecents;

    private record Gesture(OverviewSwipe swipe, FreeformTask.Request floating) {}

    private record Navigation(OverviewSwipe.FloatingAction action, FreeformTask.Request floating) {}

    private QuickstepProbe(Targets targets, FreeformTask freeform, Consumer<String> log) {
        this.targets = targets;
        this.freeform = freeform;
        this.log = log;
    }

    static void install(XposedModule module, ClassLoader loader, Consumer<String> log) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            Targets targets = Targets.resolve(loader);
            FreeformTask freeform = null;
            if (targets.finishHome != null) {
                try {
                    freeform = new FreeformTask(loader, log);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    log.accept("FREEFORM_UNAVAILABLE " + reason(failure));
                }
            }
            var probe = new QuickstepProbe(targets, freeform, log);
            hooks.add(protect(module, targets.displacement, chain -> {
                Object result = chain.proceed();
                Object handler = chain.getThisObject();
                if (targets.handler.isInstance(handler)) {
                    probe.observe(handler, (Float) chain.getArg(0));
                }
                return result;
            }));
            hooks.add(protect(module, targets.endTarget, chain -> {
                Object result = chain.proceed();
                return probe.finish(chain.getThisObject(), result);
            }));
            hooks.add(protect(module, targets.cancel, chain -> {
                probe.clear(chain.getThisObject());
                return chain.proceed();
            }));
            hooks.add(protect(module, targets.invalidate, chain -> {
                probe.clear(chain.getThisObject());
                return chain.proceed();
            }));
            if (freeform != null) {
                hooks.add(protect(module, targets.finishHome, chain -> {
                    FreeformTask.Request request = probe.takeHandoff(chain.getThisObject());
                    if (request == null) {
                        return chain.proceed();
                    }
                    Runnable afterHome = (Runnable) chain.getArg(0);
                    return chain.proceed(new Object[]{(Runnable) () -> {
                        if (afterHome != null) {
                            afterHome.run();
                        }
                        probe.freeform.launchAfterHome(request);
                    }});
                }));
                try {
                    if (targets.gestureStarted != null) {
                        hooks.add(protect(module, targets.gestureStarted, chain -> {
                            probe.beginGesture(chain.getThisObject());
                            return chain.proceed();
                        }));
                    }
                    if (targets.resumeLastTask != null && targets.lastTaskTarget != null) {
                        hooks.add(probe.finishNavigation(module, targets.resumeLastTask,
                                OverviewSwipe.FloatingAction.SHRINK));
                        probe.routesHome = true;
                    }
                    if (targets.finishRecents != null) {
                        hooks.add(probe.finishNavigation(module, targets.finishRecents,
                                OverviewSwipe.FloatingAction.DOCK));
                        probe.routesRecents = true;
                    }
                } catch (RuntimeException | LinkageError | HookFailedError failure) {
                    log.accept("FREEFORM_NAVIGATION_PARTIAL " + reason(failure));
                }
                log.accept("FREEFORM_NAVIGATION_READY home=" + probe.routesHome + " recents=" + probe.routesRecents);
            }
            log.accept("QUICKSTEP_READY hooks=" + hooks.size() + " freeform=" + (freeform != null));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError | HookFailedError failure) {
            for (var hook : hooks) {
                try {
                    hook.unhook();
                } catch (RuntimeException | HookFailedError cleanupFailure) {
                    log.accept("QUICKSTEP_UNHOOK_FAILED " + reason(cleanupFailure));
                }
            }
            log.accept("QUICKSTEP_UNAVAILABLE " + reason(failure));
        }
    }

    private XposedInterface.HookHandle finishNavigation(XposedModule module, Method method,
            OverviewSwipe.FloatingAction action) {
        return protect(module, method, chain -> {
            Navigation pending = takeNavigation(chain.getThisObject(), action);
            Object result = chain.proceed();
            if (pending != null) {
                freeform.finishNavigation(pending.floating, action);
            }
            return result;
        });
    }

    private synchronized void beginGesture(Object handler) {
        gestures.computeIfAbsent(handler, ignored -> newGesture());
    }

    private Gesture newGesture() {
        FreeformTask.Request source = freeform == null ? null : freeform.focusedWindow();
        return new Gesture(new OverviewSwipe(), source);
    }

    private static XposedInterface.HookHandle protect(XposedModule module, Method method,
            XposedInterface.Hooker hooker) {
        return module.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(hooker);
    }

    private synchronized void observe(Object handler, float displacement) {
        try {
            int axis = targets.navigationAxis(handler);
            if (axis > 0) {
                Gesture tracked = gestures.computeIfAbsent(handler, ignored -> newGesture());
                OverviewSwipe gesture = tracked.swipe;
                gesture.observe(-displacement, axis);
                if (tracked.floating == null && gesture.needsThresholdFeedback() && singleRunningTaskId(handler) > 0) {
                    gesture.requestThresholdFeedback();
                    boolean hapticRequested = acknowledgeThreshold(handler);
                    log.accept("QUICKSTEP_THRESHOLD" + gesture.diagnosticProgress()
                            + " hapticRequested=" + hapticRequested);
                }
            } else {
                gestures.remove(handler);
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            if (gestures.remove(handler) != null) {
                log.accept("QUICKSTEP_SAMPLE_UNAVAILABLE " + reason(failure));
            }
        }
    }

    private synchronized Object finish(Object handler, Object result) {
        Gesture tracked = gestures.remove(handler);
        if (tracked == null || !(result instanceof Enum<?> endTarget)) {
            return result;
        }
        OverviewSwipe gesture = tracked.swipe;
        if (tracked.floating != null) {
            return routeFloating(handler, endTarget, tracked.floating);
        }
        OverviewSwipe.Result selection = gesture.classify(endTarget.name());
        if (selection != OverviewSwipe.Result.CANDIDATE) {
            log.accept("QUICKSTEP_RELEASE target=" + endTarget.name() + " result=" + selection
                    + gesture.diagnosticProgress());
            return result;
        }
        try {
            int taskId = singleRunningTaskId(handler);
            if (taskId <= 0) {
                log.accept("QUICKSTEP_RELEASE result=TASK_COUNT");
                return result;
            }
            log.accept("QUICKSTEP_CANDIDATE target=" + endTarget.name() + " task=" + taskId
                    + gesture.diagnosticProgress());
            if (freeform != null && targets.finishHome.getDeclaringClass().isInstance(handler)) {
                FreeformTask.Request request = freeform.prepare((Context) targets.context.get(handler), taskId);
                if (request != null) {
                    handoffs.put(handler, request);
                    log.accept("FREEFORM_HANDOFF task=" + taskId);
                    return targets.homeTarget;
                }
                log.accept("FREEFORM_NOT_ADMITTED task=" + taskId);
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("QUICKSTEP_RELEASE_UNAVAILABLE " + reason(failure));
        }
        return result;
    }

    private Object routeFloating(Object handler, Enum<?> endTarget, FreeformTask.Request source) {
        var action = OverviewSwipe.floatingAction(endTarget.name(), true);
        try {
            boolean enabled = switch (action) {
                case SHRINK -> routesHome && singleRunningTaskId(handler) > 0;
                case DOCK -> routesRecents;
                case NATIVE -> false;
            };
            if (enabled && freeform.canRouteNavigation(source, action)) {
                navigation.put(handler, new Navigation(action, source));
                log.accept("FREEFORM_NAVIGATION_CAPTURED task=" + source.taskId() + " action=" + action);
                return action == OverviewSwipe.FloatingAction.SHRINK ? targets.lastTaskTarget : endTarget;
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_NAVIGATION_UNAVAILABLE " + reason(failure));
        }
        return endTarget;
    }

    private int singleRunningTaskId(Object handler) throws ReflectiveOperationException {
        Object gestureState = targets.gestureState.get(handler);
        if (gestureState == null) {
            return -1;
        }
        int[] tasks = (int[]) targets.runningTasks.invoke(gestureState, false);
        return tasks != null && tasks.length == 1 ? tasks[0] : -1;
    }

    private boolean acknowledgeThreshold(Object handler) {
        try {
            Context launcher = (Context) targets.context.get(handler);
            if (launcher == null || Settings.System.getInt(launcher.getContentResolver(),
                    Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) {
                return false;
            }
            VibratorManager manager = launcher.getSystemService(VibratorManager.class);
            Vibrator vibrator = manager == null ? null : manager.getDefaultVibrator();
            if (vibrator == null || !vibrator.hasVibrator()) {
                return false;
            }
            vibrator.vibrate(THRESHOLD_PULSE, TOUCH_FEEDBACK);
            return true;
        } catch (IllegalAccessException | RuntimeException failure) {
            log.accept("QUICKSTEP_HAPTIC_UNAVAILABLE " + reason(failure));
            return false;
        }
    }

    private synchronized void clear(Object handler) {
        gestures.remove(handler);
        navigation.remove(handler);
        FreeformTask.Request request = handoffs.remove(handler);
        if (request != null) {
            freeform.abandon(request);
        }
    }

    private synchronized Navigation takeNavigation(Object handler, OverviewSwipe.FloatingAction action) {
        Navigation pending = navigation.get(handler);
        return pending != null && pending.action == action ? navigation.remove(handler) : null;
    }

    private synchronized FreeformTask.Request takeHandoff(Object handler) {
        return handoffs.remove(handler);
    }

    private static String reason(Throwable failure) {
        return failure.getClass().getSimpleName() + ": " + failure.getMessage();
    }

    private record Targets(Class<?> handler, Method displacement, Method endTarget, Object homeTarget,
            Object lastTaskTarget, Method finishHome, Method resumeLastTask, Method finishRecents,
            Method gestureStarted, Method cancel,
            Method invalidate, Field context, Field gestureState,
            Method runningTasks, Field deviceState, Method navBarPosition, Method leftEdge,
            Method rightEdge, Constructor<?> displayInfo, Method readDisplayInfo, Field logicalWidth,
            Field logicalHeight) {

        static Targets resolve(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> logic = load(loader, "com.android.quickstep.SwipeUpAnimationLogic");
            Class<?> handler = load(loader, "com.android.quickstep.AbsSwipeUpHandler");
            Class<?> gesture = load(loader, "com.android.quickstep.GestureState");
            Class<?> gestureEndTarget = load(loader, "com.android.quickstep.GestureState$GestureEndTarget");
            Class<?> device = load(loader, "com.android.quickstep.RecentsAnimationDeviceState");
            Class<?> bar = load(loader, "com.android.quickstep.util.NavBarPosition");
            Class<?> info = load(loader, "android.view.DisplayInfo");
            if (!logic.isAssignableFrom(handler) || !gestureEndTarget.isEnum()) {
                throw new NoSuchMethodException("Quickstep swipe handler hierarchy");
            }

            Method endTarget = findEndTarget(handler, gestureEndTarget);
            Object homeTarget = null;
            Object lastTaskTarget = null;
            for (Object target : gestureEndTarget.getEnumConstants()) {
                if (((Enum<?>) target).name().equals("HOME")) {
                    homeTarget = target;
                } else if (((Enum<?>) target).name().equals("LAST_TASK")) {
                    lastTaskTarget = target;
                }
            }
            Method finishHome = homeTarget == null ? null : findHomeFinish(loader, handler);
            Constructor<?> infoConstructor = info.getDeclaredConstructor();
            infoConstructor.setAccessible(true);
            return new Targets(handler, method(logic, "updateDisplacement", void.class, float.class),
                    endTarget, homeTarget, lastTaskTarget, finishHome,
                    optionalMethod(handler, "resumeLastTask"), optionalMethod(handler, "finishCurrentTransitionToRecents"),
                    optionalMethod(handler, "onGestureStarted", boolean.class),
                    method(handler, "onGestureCancelled", void.class),
                    method(handler, "invalidateHandler", void.class), field(logic, "mContext", Context.class),
                    field(logic, "mGestureState", gesture),
                    method(gesture, "getRunningTaskIds", int[].class, boolean.class),
                    field(handler, "mDeviceState", device), method(device, "getNavBarPosition", bar),
                    method(bar, "isLeftEdge", boolean.class), method(bar, "isRightEdge", boolean.class),
                    infoConstructor, method(Display.class, "getDisplayInfo", boolean.class, info),
                    field(info, "logicalWidth", int.class), field(info, "logicalHeight", int.class));
        }

        private static Method optionalMethod(Class<?> owner, String name, Class<?>... args) {
            try {
                return method(owner, name, void.class, args);
            } catch (NoSuchMethodException unavailable) {
                return null;
            }
        }

        private static Method findHomeFinish(ClassLoader loader, Class<?> handler) {
            try {
                Class<?> launcherHandler = load(loader, "com.android.quickstep.LauncherSwipeHandlerV2");
                return handler.isAssignableFrom(launcherHandler)
                        ? method(launcherHandler, "finishRecentsControllerToHome", void.class, Runnable.class)
                        : null;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return null;
            }
        }

        int navigationAxis(Object target) throws ReflectiveOperationException {
            Context launcher = (Context) context.get(target);
            DisplayManager manager = launcher.getSystemService(DisplayManager.class);
            Display display = manager.getDisplay(Display.DEFAULT_DISPLAY);
            Object state = deviceState.get(target);
            if (display == null || state == null) {
                return 0;
            }
            Object nav = navBarPosition.invoke(state);
            Object info = displayInfo.newInstance();
            if (nav == null || !(Boolean) readDisplayInfo.invoke(display, info)) {
                return 0;
            }
            boolean verticalBar = (Boolean) leftEdge.invoke(nav) || (Boolean) rightEdge.invoke(nav);
            return (verticalBar ? logicalWidth : logicalHeight).getInt(info);
        }

        private static Method findEndTarget(Class<?> type, Class<?> result) throws NoSuchMethodException {
            List<Method> candidates = new ArrayList<>();
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals("calculateEndTarget") && method.getReturnType() == result
                        && !Modifier.isStatic(method.getModifiers())) {
                    candidates.add(method);
                }
            }
            if (candidates.size() != 1) {
                throw new NoSuchMethodException("calculateEndTarget candidates=" + candidates.size());
            }
            Method method = candidates.get(0);
            method.setAccessible(true);
            return method;
        }

        private static Class<?> load(ClassLoader loader, String name) throws ClassNotFoundException {
            return Class.forName(name, false, loader);
        }

        private static Method method(Class<?> owner, String name, Class<?> result,
                Class<?>... params) throws NoSuchMethodException {
            Method method = owner.getDeclaredMethod(name, params);
            if (method.getReturnType() != result || Modifier.isStatic(method.getModifiers())) {
                throw new NoSuchMethodException(owner.getSimpleName() + "." + name);
            }
            method.setAccessible(true);
            return method;
        }

        private static Field field(Class<?> owner, String name, Class<?> type)
                throws NoSuchFieldException {
            for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
                Field member;
                try {
                    member = current.getDeclaredField(name);
                } catch (NoSuchFieldException missing) {
                    continue;
                }
                if (member.getType() != type || Modifier.isStatic(member.getModifiers())) {
                    break;
                }
                member.setAccessible(true);
                return member;
            }
            throw new NoSuchFieldException(owner.getSimpleName() + "." + name);
        }
    }
}
