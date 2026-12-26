package io.github.azip52.nativefloating;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.error.HookFailedError;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Routes a qualifying Quickstep gesture into native freeform after the Home animation. */
final class QuickstepProbe {
    private static final VibrationEffect THRESHOLD_PULSE =
            VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE);
    private static final VibrationAttributes TOUCH_FEEDBACK =
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH);

    private final Targets targets;
    private final Consumer<String> log;
    private final FreeformTask freeform;
    private final OverviewGuide.Binding guideViews;
    private Contact contact;
    private final WeakHashMap<Object, FreeformTask.ClosingTask> closingTasks = new WeakHashMap<>();
    private final WeakHashMap<Object, FreeformTask.Request> handoffs = new WeakHashMap<>();

    private QuickstepProbe(Targets targets, FreeformTask freeform, OverviewGuide.Binding guideViews,
            Consumer<String> log) {
        this.targets = targets;
        this.freeform = freeform;
        this.guideViews = guideViews;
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
            OverviewGuide.Binding views = null;
            try {
                views = OverviewGuide.Binding.resolve(loader, targets.handler);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                log.accept("OVERVIEW_GUIDE_UNAVAILABLE " + unavailable);
            }
            var probe = new QuickstepProbe(targets, freeform, views, log);
            hooks.add(protect(module, targets.motion, probe::onMotion));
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
            }
            if (freeform != null) {
                probe.watchClosingTasks(module, loader, hooks);
                FloatingNavigation.install(module, loader, freeform, log);
            }
            log.accept("QUICKSTEP_READY hooks=" + hooks.size() + " freeform=" + (freeform != null)
                    + " guide=" + (views != null));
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

    private static XposedInterface.HookHandle protect(XposedModule module, Method method,
            XposedInterface.Hooker hooker) {
        return module.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(hooker);
    }

    private void watchClosingTasks(XposedModule module, ClassLoader loader, List<XposedInterface.HookHandle> hooks) {
        try {
            RecentsTransition transition = RecentsTransition.resolve(loader, targets.handler);
            hooks.add(protect(module, transition.start, chain -> {
                rememberClosingTask(chain.getThisObject(), transition, chain.getArg(1), chain.getArg(2));
                return chain.proceed();
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError | HookFailedError failure) {
            log.accept("QUICKSTEP_TRANSITION_TARGET_UNAVAILABLE " + reason(failure));
        }
    }

    private synchronized void rememberClosingTask(Object handler, RecentsTransition transition,
            Object animationTargets, Object info) {
        closingTasks.remove(handler);
        if (expandedTaskId() <= 0) {
            return;
        }
        try {
            Context launcher = (Context) targets.context.get(handler);
            var candidates = new HashSet<FreeformTask.ClosingTask>();
            if (info != null) {
                for (Object change : (List<?>) transition.changes.invoke(info)) {
                    if ((Integer) transition.changeMode.invoke(change) == transition.toBack) {
                        addClosingTask(candidates, transition.changeTask.invoke(change), launcher);
                    }
                }
            } else if (animationTargets != null) {
                // Legacy callbacks only carry RemoteAnimationTargets for the same animation.
                for (Object app : (Object[]) transition.apps.get(animationTargets)) {
                    if (app != null && transition.appMode.getInt(app) == transition.closing) {
                        addClosingTask(candidates, transition.appTask.get(app), launcher);
                    }
                }
            }
            if (candidates.size() == 1) {
                closingTasks.put(handler, candidates.iterator().next());
                if (contact != null && contact.handler == handler && !contact.released) updateGuide(contact);
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("QUICKSTEP_TRANSITION_TARGET_UNAVAILABLE " + reason(failure));
        }
    }

    private void addClosingTask(Set<FreeformTask.ClosingTask> candidates, Object info, Context launcher)
            throws ReflectiveOperationException {
        FreeformTask.ClosingTask task = freeform.closingFullscreen(info, launcher);
        if (task != null) {
            candidates.add(task);
        }
    }

    // OtherActivityInputConsumer receives only the app-to-overview gesture. Observe without
    // consuming it. The last UP sample must precede Quickstep's synchronous end-target decision.
    private Object onMotion(XposedInterface.Chain chain) throws Throwable {
        MotionEvent event = (MotionEvent) chain.getArg(0);
        Object consumer = chain.getThisObject();
        int action = event.getActionMasked();
        // Quickstep's input monitor supplies display coordinates, already adjusted by
        // RotationTouchHelper. This is not a local event delivered to an Android View.
        float x = event.getX();
        float y = event.getY();
        Contact current = contact;
        if (action == MotionEvent.ACTION_DOWN) {
            resetContact();
            if (freeform != null && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                    && event.getPointerCount() == 1 && (Integer) targets.displayId.invoke(event) == Display.DEFAULT_DISPLAY) {
                contact = new Contact(consumer, event.getDownTime(), x, y);
            }
        } else if (current != null && current.consumer == consumer && !current.released) {
            if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1
                    || event.getDownTime() != current.downTime) {
                resetContact();
            } else if (action == MotionEvent.ACTION_UP) {
                sample(current, x, y, true);
            } else if (action == MotionEvent.ACTION_MOVE) {
                // Quickstep may create the handler during this MOVE.
                Object result = chain.proceed();
                if (contact == current) sample(current, x, y, false);
                return result;
            }
        }
        return chain.proceed();
    }

    private final class Contact implements ViewTreeObserver.OnPreDrawListener {
        final Object consumer;
        final long downTime;
        final float startX, startY;
        Object handler;
        OverviewSwipe swipe;
        OverviewGuide guide;
        int previewTask = -1;
        boolean permitted;
        boolean released;
        ViewTreeObserver observer;

        Contact(Object consumer, long downTime, float startX, float startY) {
            this.consumer = consumer;
            this.downTime = downTime;
            this.startX = startX;
            this.startY = startY;
        }

        void awaitOverview() throws IllegalAccessException {
            if (observer == null && guideViews != null && guideViews.paused() != null
                    && guideViews.panel().get(handler) instanceof ViewGroup panel && panel.isAttachedToWindow()) {
                observer = panel.getViewTreeObserver();
                observer.addOnPreDrawListener(this);
            }
        }

        void stopWaiting() {
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer = null;
        }

        @Override public boolean onPreDraw() {
            if (observer == null || contact != this || released) {
                stopWaiting();
                return true;
            }
            try {
                if (guideViews.paused().getBoolean(handler)) {
                    swipe.overviewPaused();
                    updateGuide(this);
                }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                resetContact();
                log.accept("OVERVIEW_PAUSE_UNAVAILABLE " + failure);
            }
            return true;
        }
    }

    private void resetContact() {
        Contact old = contact;
        contact = null;
        if (old == null) return;
        old.stopWaiting();
        if (old.guide != null) old.guide.close();
    }

    private void sample(Contact current, float x, float y, boolean release) {
        try {
            Object handler = targets.interactionHandler.get(current.consumer);
            if (handler == null && current.handler == null && !release) return;
            if (handler == null || !targets.finishHome.getDeclaringClass().isInstance(handler)
                    || (current.handler != null && current.handler != handler)) {
                resetContact();
                return;
            }
            OverviewSwipe.Screen screen = targets.screen(handler);
            if (screen == null) {
                resetContact();
                return;
            }
            if (current.handler == null) {
                current.handler = handler;
                current.swipe = new OverviewSwipe(screen, current.startX, current.startY);
            }
            current.swipe.observe(screen, x, y);
            if (current.swipe.phase() == OverviewSwipe.Phase.NATIVE) {
                if (!screen.equals(current.swipe.screen())) {
                    log.accept("QUICKSTEP_DISPLAY_CHANGED from=" + current.swipe.screen() + " to=" + screen);
                }
                resetContact();
                return;
            }
            current.released = release;
            updateGuide(current);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            resetContact();
            log.accept("QUICKSTEP_SAMPLE_UNAVAILABLE " + failure);
        }
    }

    private void updateGuide(Contact current) throws ReflectiveOperationException {
        OverviewSwipe gesture = current.swipe;
        if (gesture.phase() == OverviewSwipe.Phase.PENDING && !current.released) {
            current.awaitOverview();
            return;
        }
        current.stopWaiting();
        if (current.released && current.guide != null) current.guide.released();
        if (gesture.phase() == OverviewSwipe.Phase.HIDDEN || gesture.phase() == OverviewSwipe.Phase.PENDING) {
            if (current.guide != null) current.guide.close();
            current.guide = null;
            return;
        }
        Object handler = current.handler;
        if (current.previewTask <= 0) {
            int[] running = runningTaskIds(handler);
            int expanded = expandedTaskId();
            FreeformTask.ClosingTask closing = closingTasks.get(handler);
            int task = closing != null && closing.matches(running, expanded)
                    ? closing.taskId() : OverviewSwipe.creationTaskId(running, expanded);
            if (task <= 0) return;
            current.previewTask = task;
            current.permitted = freeform.canPreview((Context) targets.context.get(handler), task);
        }
        if (!current.permitted) return;
        if (!current.released && guideViews != null) {
            if (current.guide == null && guideViews.panel().get(handler) instanceof ViewGroup panel
                    && panel.isAttachedToWindow() && panel.getRootView().getWidth() > 0) {
                current.guide = new OverviewGuide(panel, guideViews, gesture.screen(), current.previewTask, log);
            }
            if (current.guide != null) current.guide.show(gesture.phase());
        }
        if (gesture.needsThresholdFeedback()) {
            gesture.requestThresholdFeedback();
            boolean hapticRequested = acknowledgeThreshold(handler);
            log.accept("QUICKSTEP_THRESHOLD" + gesture.diagnosticProgress() + " hapticRequested=" + hapticRequested);
        }
    }

    private synchronized Object finish(Object handler, Object result) {
        FreeformTask.ClosingTask closing = closingTasks.remove(handler);
        Contact current = contact;
        if (current == null || current.handler != handler) return result;
        try {
            if (!current.released || !(result instanceof Enum<?> endTarget)) return result;
            return select(handler, current, closing, endTarget);
        } finally {
            if (!handoffs.containsKey(handler)) resetContact();
        }
    }

    private Object select(Object handler, Contact current, FreeformTask.ClosingTask closing, Enum<?> endTarget) {
        OverviewSwipe gesture = current.swipe;
        Object result = endTarget;
        OverviewSwipe.Result selection = gesture.classify(endTarget.name());
        if (selection != OverviewSwipe.Result.CANDIDATE) {
            log.accept("QUICKSTEP_RELEASE target=" + endTarget.name() + " result=" + selection
                    + gesture.diagnosticProgress());
            return result;
        }
        try {
            int[] runningTasks = runningTaskIds(handler);
            int expanded = expandedTaskId();
            boolean fromTransition = closing != null && closing.matches(runningTasks, expanded);
            int taskId = fromTransition ? closing.taskId() : OverviewSwipe.creationTaskId(runningTasks, expanded);
            if (taskId <= 0 || (current.previewTask > 0 && current.previewTask != taskId)) {
                log.accept("QUICKSTEP_RELEASE target=" + endTarget.name() + " result=TASK_COUNT"
                        + " running=" + Arrays.toString(runningTasks) + " expanded=" + expanded
                        + gesture.diagnosticProgress());
                return result;
            }
            if (!current.permitted) {
                log.accept("FREEFORM_NOT_ADMITTED task=" + taskId);
                return result;
            }
            log.accept("QUICKSTEP_CANDIDATE target=" + endTarget.name() + " task=" + taskId
                    + (fromTransition ? " source=closing_transition" : "")
                    + gesture.diagnosticProgress());
            FreeformTask.Request request = freeform.prepare((Context) targets.context.get(handler),
                    taskId, fromTransition ? closing.token() : null);
            if (request != null) {
                handoffs.put(handler, request);
                log.accept("FREEFORM_HANDOFF task=" + taskId);
                return targets.homeTarget;
            }
            log.accept("FREEFORM_NOT_ADMITTED task=" + taskId);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("QUICKSTEP_RELEASE_UNAVAILABLE " + reason(failure));
        }
        return result;
    }

    private int[] runningTaskIds(Object handler) throws ReflectiveOperationException {
        Object gestureState = targets.gestureState.get(handler);
        return gestureState == null ? null : (int[]) targets.runningTasks.invoke(gestureState, false);
    }

    private int expandedTaskId() {
        return freeform == null ? -1 : freeform.expandedTaskId();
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
        if (contact != null && contact.handler == handler) resetContact();
        closingTasks.remove(handler);
        FreeformTask.Request request = handoffs.remove(handler);
        if (request != null) {
            freeform.abandon(request);
        }
    }

    private synchronized FreeformTask.Request takeHandoff(Object handler) {
        if (contact != null && contact.handler == handler) resetContact();
        return handoffs.remove(handler);
    }

    private static String reason(Throwable failure) {
        return failure.getClass().getSimpleName() + ": " + failure.getMessage();
    }

    private record RecentsTransition(Method start, Method changes, Method changeMode, Method changeTask, int toBack,
            Field apps, Field appMode, Field appTask, int closing) {
        static RecentsTransition resolve(ClassLoader loader, Class<?> handler) throws ReflectiveOperationException {
            Class<?> controller = Targets.load(loader, "com.android.quickstep.RecentsAnimationController");
            Class<?> targets = Targets.load(loader, "com.android.quickstep.RecentsAnimationTargets");
            Class<?> info = Targets.load(loader, "android.window.TransitionInfo");
            Class<?> change = Targets.load(loader, "android.window.TransitionInfo$Change");
            Class<?> app = Targets.load(loader, "android.view.RemoteAnimationTarget");
            return new RecentsTransition(Targets.method(handler, "onRecentsAnimationStart", void.class,
                    controller, targets, info), info.getMethod("getChanges"), change.getMethod("getMode"),
                    change.getMethod("getTaskInfo"), android.view.WindowManager.class.getField("TRANSIT_TO_BACK").getInt(null),
                    targets.getField("unfilteredApps"), app.getField("mode"), app.getField("taskInfo"),
                    app.getField("MODE_CLOSING").getInt(null));
        }
    }

    private record Targets(Class<?> handler, Method motion, Field interactionHandler, Method displayId,
            Method endTarget, Object homeTarget,
            Method finishHome, Method cancel,
            Method invalidate, Field context, Field gestureState,
            Method runningTasks, Field deviceState, Method navBarPosition, Method leftEdge,
            Method rightEdge, Constructor<?> displayInfo, Method readDisplayInfo, Field logicalWidth,
            Field logicalHeight, Field rotation) {

        static Targets resolve(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> logic = load(loader, "com.android.quickstep.SwipeUpAnimationLogic");
            Class<?> handler = load(loader, "com.android.quickstep.AbsSwipeUpHandler");
            Class<?> consumer = load(loader, "com.android.quickstep.inputconsumers.OtherActivityInputConsumer");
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
            for (Object target : gestureEndTarget.getEnumConstants()) {
                if (((Enum<?>) target).name().equals("HOME")) {
                    homeTarget = target;
                    break;
                }
            }
            Method finishHome = homeTarget == null ? null : findHomeFinish(loader, handler);
            Constructor<?> infoConstructor = info.getDeclaredConstructor();
            infoConstructor.setAccessible(true);
            return new Targets(handler, method(consumer, "onMotionEvent", void.class, MotionEvent.class),
                    field(consumer, "mInteractionHandler", handler), InputEvent.class.getMethod("getDisplayId"),
                    endTarget, homeTarget, finishHome, method(handler, "onGestureCancelled", void.class),
                    method(handler, "invalidateHandler", void.class), field(logic, "mContext", Context.class),
                    field(logic, "mGestureState", gesture),
                    method(gesture, "getRunningTaskIds", int[].class, boolean.class),
                    field(handler, "mDeviceState", device), method(device, "getNavBarPosition", bar),
                    method(bar, "isLeftEdge", boolean.class), method(bar, "isRightEdge", boolean.class),
                    infoConstructor, method(Display.class, "getDisplayInfo", boolean.class, info),
                    field(info, "logicalWidth", int.class), field(info, "logicalHeight", int.class),
                    field(info, "rotation", int.class));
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

        OverviewSwipe.Screen screen(Object target) throws ReflectiveOperationException {
            Context launcher = (Context) context.get(target);
            DisplayManager manager = launcher.getSystemService(DisplayManager.class);
            Display display = manager.getDisplay(Display.DEFAULT_DISPLAY);
            Object state = deviceState.get(target);
            if (display == null || state == null) {
                return null;
            }
            Object nav = navBarPosition.invoke(state);
            Object info = displayInfo.newInstance();
            if (nav == null || !(Boolean) readDisplayInfo.invoke(display, info)) {
                return null;
            }
            OverviewSwipe.Edge edge = (Boolean) leftEdge.invoke(nav) ? OverviewSwipe.Edge.LEFT
                    : (Boolean) rightEdge.invoke(nav) ? OverviewSwipe.Edge.RIGHT : OverviewSwipe.Edge.BOTTOM;
            // Display.getRotation() may follow Launcher's temporary fixed rotation while
            // getDisplayInfo() still describes the landscape input viewport. Use one snapshot.
            return new OverviewSwipe.Screen(logicalWidth.getInt(info), logicalHeight.getInt(info),
                    rotation.getInt(info), edge);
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
