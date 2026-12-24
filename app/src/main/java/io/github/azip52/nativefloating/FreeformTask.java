package io.github.azip52.nativefloating;

import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.view.Display;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Consumer;

/** Submits one existing task to the device's native freeform window manager. */
final class FreeformTask {
    private static final int FULLSCREEN = 1;
    private static final int FREEFORM = 5;
    private static final int STANDARD_ACTIVITY = 1;
    private static final int TRANSIT_CHANGE = 6;
    private static final int DEFAULT_DISPLAY = Display.DEFAULT_DISPLAY;
    private static final int MAX_TASKS = 32;
    private static final long REQUEST_LIFETIME_MS = 3_000;
    private static final long VERIFY_DELAY_MS = 250;
    private static final long CONTROL_REFRESH_MS = 250;
    private static final long MAXIMIZE_RETRY_MS = 1_000;
    private static final int VERIFY_ATTEMPTS = 4;
    private static final int WINDOW_INSETS = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
    private static final String FEATURE_FREEFORM = "android.software.freeform_window_management";
    private static final String MANAGE_TASKS = "android.permission.MANAGE_ACTIVITY_TASKS";

    private final Platform platform;
    private final int userId;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<String> log;
    private final Runnable refreshControls = this::refreshControls;
    private Request inFlight;
    private Managed managed;
    private Request maximizing;

    FreeformTask(ClassLoader loader, Consumer<String> log) throws ReflectiveOperationException {
        platform = Platform.resolve(loader);
        userId = (Integer) UserHandle.class.getMethod("getIdentifier").invoke(Process.myUserHandle());
        this.log = log;
    }

    record Request(Context launcher, int taskId, IBinder token, Rect originalBounds, long expiresAt) {}

    private record Managed(Request request, FreeformControls controls) {}

    Request prepare(Context launcher, int taskId) {
        try {
            if (inFlight != null || !canOrganize(launcher)) {
                return null;
            }
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, taskId);
            if (!eligible(task, launcher) || hasFreeform(tasks)) {
                return null;
            }
            Object token = platform.token.get(task);
            Rect bounds = platform.bounds(task);
            if (token == null || bounds.isEmpty()) {
                return null;
            }
            Request request = new Request(launcher, taskId, platform.binder(token), bounds,
                    SystemClock.uptimeMillis() + REQUEST_LIFETIME_MS);
            if (request.token == null) {
                return null;
            }
            inFlight = request;
            main.postAtTime(() -> abandon(request), request.expiresAt);
            return request;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_PREFLIGHT_FAILED " + describe(failure));
            return null;
        }
    }

    void launchAfterHome(Request request) {
        main.post(() -> apply(request));
    }

    void abandon(Request request) {
        if (inFlight == request) {
            inFlight = null;
        }
    }

    private void apply(Request request) {
        if (inFlight != request || SystemClock.uptimeMillis() >= request.expiresAt) {
            abandon(request);
            return;
        }
        try {
            if (!canOrganize(request.launcher)) {
                abandon(request);
                log.accept("FREEFORM_SKIPPED task=" + request.taskId + " reason=device_state");
                return;
            }
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (!eligible(task, request.launcher) || !sameTask(task, request) || hasFreeform(tasks)
                    || !isAtHomeOrOnTask(tasks, request)) {
                abandon(request);
                log.accept("FREEFORM_SKIPPED task=" + request.taskId + " reason=task_changed");
                return;
            }

            Rect bounds = initialBounds(request);
            if (bounds.isEmpty()) {
                abandon(request);
                log.accept("FREEFORM_SKIPPED task=" + request.taskId + " reason=display_bounds");
                return;
            }
            Object organizerToken = platform.token.get(task);
            Object transaction = platform.newTransaction.newInstance();
            platform.setWindowingMode.invoke(transaction, organizerToken, FREEFORM);
            platform.setBounds.invoke(transaction, organizerToken, bounds);
            platform.setAlwaysOnTop.invoke(transaction, organizerToken, true);
            platform.reorder.invoke(transaction, organizerToken, true);
            platform.startTransition.invoke(platform.newOrganizer.newInstance(), TRANSIT_CHANGE, transaction);
            log.accept("FREEFORM_REQUEST task=" + request.taskId + " bounds=" + bounds.toShortString());
            main.postDelayed(() -> verify(request, VERIFY_ATTEMPTS), VERIFY_DELAY_MS);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            abandon(request);
            log.accept("FREEFORM_REQUEST_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private void verify(Request request, int attempts) {
        if (inFlight != request) {
            return;
        }
        try {
            Object task = platform.find(platform.tasks(), request.taskId);
            if (sameTask(task, request) && platform.mode(task) == FREEFORM) {
                abandon(request);
                log.accept("FREEFORM_ENTERED task=" + request.taskId
                        + " bounds=" + platform.bounds(task).toShortString()
                        + " alwaysOnTop=" + platform.alwaysOnTop(task));
                attachControls(request, task);
                return;
            }
            if (attempts > 1) {
                main.postDelayed(() -> verify(request, attempts - 1), VERIFY_DELAY_MS);
                return;
            }
            log.accept("FREEFORM_NOT_CONFIRMED task=" + request.taskId);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_VERIFY_FAILED task=" + request.taskId + " " + describe(failure));
        }
        abandon(request);
    }

    private void attachControls(Request request, Object task) {
        releaseControls();
        try {
            managed = new Managed(request, new FreeformControls(request.launcher, () -> maximize(request)));
            refreshControls();
        } catch (RuntimeException failure) {
            releaseControls();
            clearAlwaysOnTop(task, request);
            log.accept("FREEFORM_CONTROLS_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private void refreshControls() {
        Managed current = managed;
        if (current == null) {
            return;
        }
        Request request = current.request;
        Object task = null;
        try {
            List<?> tasks = platform.tasks();
            task = platform.find(tasks, request.taskId);
            if (!sameTask(task, request)) {
                releaseControls();
                return;
            }
            int mode = platform.mode(task);
            if (mode != FREEFORM) {
                if (mode == FULLSCREEN && maximizing == request) {
                    log.accept("FREEFORM_MAXIMIZED task=" + request.taskId);
                }
                releaseControls();
                if (mode == FULLSCREEN) {
                    clearAlwaysOnTop(task, request);
                }
                return;
            }
            if (platform.isVisible.getBoolean(task) && controlsAllowed(request, tasks)) {
                if (current.controls.show(platform.bounds(task))) {
                    log.accept("FREEFORM_CONTROLS_SHOWN task=" + request.taskId);
                }
            } else {
                current.controls.hide();
            }
            main.postDelayed(refreshControls, CONTROL_REFRESH_MS);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            releaseControls();
            clearAlwaysOnTop(task, request);
            log.accept("FREEFORM_CONTROLS_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private boolean controlsAllowed(Request request, List<?> tasks) throws IllegalAccessException {
        if (!screenAllowsControls(request.launcher)) {
            return false;
        }
        for (Object task : tasks) {
            if (!platform.isFocused.getBoolean(task)) {
                continue;
            }
            if (platform.userId.getInt(task) != userId) {
                return false;
            }
            ComponentName activity = (ComponentName) platform.topActivity.get(task);
            if (activity == null || isSystemPrompt(activity)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSystemPrompt(ComponentName activity) {
        return switch (activity.getPackageName()) {
            case "com.android.systemui", "com.android.permissioncontroller", "com.google.android.permissioncontroller",
                    "com.android.packageinstaller", "com.google.android.packageinstaller" -> true;
            case "com.android.settings" -> activity.getClassName().startsWith("com.android.settings.password.");
            default -> false;
        };
    }

    private void maximize(Request request) {
        if (managed == null || managed.request != request || maximizing == request) {
            return;
        }
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (!canOrganize(request.launcher) || !controlsAllowed(request, tasks)
                    || !sameTask(task, request) || platform.mode(task) != FREEFORM
                    || !platform.isVisible.getBoolean(task)) {
                return;
            }
            Object token = platform.token.get(task);
            Object transaction = platform.newTransaction.newInstance();
            platform.setAlwaysOnTop.invoke(transaction, token, false);
            platform.setWindowingMode.invoke(transaction, token, FULLSCREEN);
            platform.setBounds.invoke(transaction, token, null);
            platform.reorder.invoke(transaction, token, true);
            platform.startTransition.invoke(platform.newOrganizer.newInstance(), TRANSIT_CHANGE, transaction);
            maximizing = request;
            main.postDelayed(() -> {
                if (maximizing == request) {
                    maximizing = null;
                }
            }, MAXIMIZE_RETRY_MS);
            log.accept("FREEFORM_MAXIMIZE_REQUEST task=" + request.taskId);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_MAXIMIZE_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private void clearAlwaysOnTop(Object task, Request request) {
        try {
            if (!sameTask(task, request)) {
                return;
            }
            int mode = platform.mode(task);
            if ((mode != FREEFORM && mode != FULLSCREEN) || !platform.alwaysOnTop(task)) {
                return;
            }
            Object transaction = platform.newTransaction.newInstance();
            platform.setAlwaysOnTop.invoke(transaction, platform.token.get(task), false);
            platform.applyTransaction.invoke(platform.newOrganizer.newInstance(), transaction);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_LAYER_CLEANUP_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private void releaseControls() {
        main.removeCallbacks(refreshControls);
        if (managed != null) {
            managed.controls.hide();
            managed = null;
        }
        maximizing = null;
    }

    private boolean canOrganize(Context launcher) throws ReflectiveOperationException {
        if (launcher == null || launcher.checkSelfPermission(MANAGE_TASKS) != PackageManager.PERMISSION_GRANTED
                || launcher.checkSelfPermission(FreeformControls.OVERLAY_PERMISSION) != PackageManager.PERMISSION_GRANTED
                || !launcher.getPackageManager().hasSystemFeature(FEATURE_FREEFORM)) {
            return false;
        }
        return screenAllowsControls(launcher) && !(Boolean) platform.isInLockTaskMode.invoke(platform.service());
    }

    private static boolean screenAllowsControls(Context launcher) {
        KeyguardManager keyguard = launcher.getSystemService(KeyguardManager.class);
        PowerManager power = launcher.getSystemService(PowerManager.class);
        return keyguard != null && !keyguard.isKeyguardLocked() && power != null && power.isInteractive();
    }

    private boolean eligible(Object task, Context launcher) throws ReflectiveOperationException {
        if (task == null || platform.userId.getInt(task) != userId
                || platform.displayId.getInt(task) != DEFAULT_DISPLAY
                || platform.mode(task) != FULLSCREEN
                || (Integer) platform.getActivityType.invoke(task) != STANDARD_ACTIVITY
                || !platform.isRunning.getBoolean(task) || !platform.isResizeable.getBoolean(task)
                || !platform.supportsMultiWindow.getBoolean(task)) {
            return false;
        }
        ComponentName top = (ComponentName) platform.topActivity.get(task);
        return top != null && !launcher.getPackageName().equals(top.getPackageName());
    }

    private boolean hasFreeform(List<?> tasks) throws ReflectiveOperationException {
        for (Object task : tasks) {
            if (platform.displayId.getInt(task) == DEFAULT_DISPLAY && platform.isRunning.getBoolean(task)
                    && platform.mode(task) == FREEFORM) {
                return true;
            }
        }
        return false;
    }

    private boolean sameTask(Object task, Request request) throws ReflectiveOperationException {
        Object token = task == null ? null : platform.token.get(task);
        return token != null && request.token.equals(platform.binder(token));
    }

    private boolean isAtHomeOrOnTask(List<?> tasks, Request request) throws ReflectiveOperationException {
        if (tasks.isEmpty()) {
            return false;
        }
        Object first = tasks.get(0);
        ComponentName top = (ComponentName) platform.topActivity.get(first);
        return platform.taskId.getInt(first) == request.taskId
                || top != null && request.launcher.getPackageName().equals(top.getPackageName());
    }

    private Rect initialBounds(Request request) {
        Display display = request.launcher.getSystemService(DisplayManager.class)
                .getDisplay(DEFAULT_DISPLAY);
        if (display == null) {
            return new Rect();
        }
        Context windowContext = request.launcher.createWindowContext(display,
                WindowManager.LayoutParams.TYPE_APPLICATION, null);
        WindowMetrics metrics = windowContext.getSystemService(WindowManager.class).getMaximumWindowMetrics();
        Rect safe = new Rect(metrics.getBounds());
        int preferredWidth = Math.round(safe.width() * 0.56f);
        Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(WINDOW_INSETS);
        safe.inset(insets.left, insets.top, insets.right, insets.bottom);
        if (safe.isEmpty()) {
            return new Rect();
        }
        float aspect = (float) request.originalBounds.width() / request.originalBounds.height();
        int width = Math.min(Math.min(preferredWidth, safe.width()), Math.round(safe.height() * aspect));
        int height = Math.min(safe.height(), Math.round(width / aspect));
        int left = safe.left + (safe.width() - width) / 2;
        int top = safe.top + (safe.height() - height) / 2;
        return new Rect(left, top, left + width, top + height);
    }

    private static String describe(Throwable failure) {
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }

    private record Platform(Method getService, Method getTasks, Method isInLockTaskMode,
            Field taskId, Field token, Field displayId, Field userId, Field topActivity,
            Field isRunning, Field isResizeable, Field supportsMultiWindow, Field isFocused, Field isVisible,
            Field configuration, Field windowConfiguration, Method getWindowingMode, Method getActivityType,
            Method getBounds, Method isAlwaysOnTop,
            Method asBinder, Constructor<?> newTransaction, Constructor<?> newOrganizer,
            Method setWindowingMode, Method setBounds, Method setAlwaysOnTop, Method reorder,
            Method startTransition, Method applyTransaction) {

        static Platform resolve(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> taskManager = Class.forName("android.app.ActivityTaskManager", false, loader);
            Class<?> service = Class.forName("android.app.IActivityTaskManager", false, loader);
            Class<?> task = Class.forName("android.app.TaskInfo", false, loader);
            Class<?> config = Class.forName("android.app.WindowConfiguration", false, loader);
            Class<?> token = Class.forName("android.window.WindowContainerToken", false, loader);
            Class<?> transaction = Class.forName("android.window.WindowContainerTransaction", false, loader);
            Class<?> organizer = Class.forName("android.window.WindowOrganizer", false, loader);
            return new Platform(taskManager.getMethod("getService"),
                    service.getMethod("getTasks", int.class, boolean.class, boolean.class, int.class),
                    service.getMethod("isInLockTaskMode"), task.getField("taskId"), task.getField("token"),
                    task.getField("displayId"), task.getField("userId"), task.getField("topActivity"),
                    task.getField("isRunning"), task.getField("isResizeable"), task.getField("supportsMultiWindow"),
                    task.getField("isFocused"), task.getField("isVisible"),
                    task.getField("configuration"), Configuration.class.getField("windowConfiguration"),
                    task.getMethod("getWindowingMode"), task.getMethod("getActivityType"), config.getMethod("getBounds"),
                    config.getMethod("isAlwaysOnTop"),
                    token.getMethod("asBinder"), transaction.getConstructor(), organizer.getConstructor(),
                    transaction.getMethod("setWindowingMode", token, int.class),
                    transaction.getMethod("setBounds", token, Rect.class),
                    transaction.getMethod("setAlwaysOnTop", token, boolean.class),
                    transaction.getMethod("reorder", token, boolean.class),
                    organizer.getMethod("startNewTransition", int.class, transaction),
                    organizer.getMethod("applyTransaction", transaction));
        }

        Object service() throws ReflectiveOperationException {
            return getService.invoke(null);
        }

        List<?> tasks() throws ReflectiveOperationException {
            return (List<?>) getTasks.invoke(service(), MAX_TASKS, false, false, DEFAULT_DISPLAY);
        }

        Object find(List<?> tasks, int id) throws IllegalAccessException {
            for (Object task : tasks) {
                if (taskId.getInt(task) == id) {
                    return task;
                }
            }
            return null;
        }

        int mode(Object task) throws ReflectiveOperationException {
            return (Integer) getWindowingMode.invoke(task);
        }

        Rect bounds(Object task) throws ReflectiveOperationException {
            return new Rect((Rect) getBounds.invoke(windowConfiguration.get(configuration.get(task))));
        }

        boolean alwaysOnTop(Object task) throws ReflectiveOperationException {
            return (Boolean) isAlwaysOnTop.invoke(windowConfiguration.get(configuration.get(task)));
        }

        IBinder binder(Object token) throws ReflectiveOperationException {
            return (IBinder) asBinder.invoke(token);
        }
    }
}
