package io.github.azip52.nativefloating;

import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.view.Display;
import android.view.Choreographer;
import android.view.WindowManager;
import android.view.WindowMetrics;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;

/** Coordinates a single native freeform task and the tasks minimized to the dock. */
final class FreeformTask {
    private static final int FULLSCREEN = 1;
    private static final int FREEFORM = 5;
    private static final int STANDARD_ACTIVITY = 1;
    private static final int TRANSIT_CHANGE = 6;
    private static final int DEFAULT_DISPLAY = Display.DEFAULT_DISPLAY;
    private static final int MAX_TASKS = 32;
    private static final int MAX_MANAGED_APPS = 3;
    private static final long REQUEST_LIFETIME_MS = 3_000;
    private static final long CONTROL_REFRESH_MS = 250;
    private static final long MOVE_INTERVAL_MS = 32;
    private static final long NAVIGATION_TIMEOUT_MS = 1_000;
    private static final long VIDEO_HANDOFF_TIMEOUT_MS = 1_200;
    private static final long VIDEO_HANDOFF_POLL_MS = 50;
    private static final long CHANGE_TIMEOUT_MS = 2_000;
    private static final String FEATURE_FREEFORM = "android.software.freeform_window_management";
    private static final String MANAGE_TASKS = "android.permission.MANAGE_ACTIVITY_TASKS";
    private static final ComponentName VLC_VIDEO =
            new ComponentName("org.videolan.vlc", "org.videolan.vlc.gui.video.VideoPlayerActivity");

    private final Platform platform;
    private final ViewportWire viewportWire;
    private final IBinder viewportOwner = new Binder();
    private final int userId;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<String> log;
    private final Runnable refreshControls = this::refreshControls;
    private final Runnable applyMove = this::applyMove;
    private final Choreographer.FrameCallback presentFrame = frameTime -> {
        frameScheduled = false;
        presentMove();
    };
    private final LinkedHashMap<Integer, Docked> docked = new LinkedHashMap<>();
    private Entry inFlight;
    private Managed managed;
    private FreeformDock dock;
    private Change change;
    private WindowDrag windowDrag;
    private boolean frameScheduled;

    FreeformTask(ClassLoader loader, Consumer<String> log) throws ReflectiveOperationException {
        platform = Platform.resolve(loader);
        ViewportWire wire;
        try {
            wire = new ViewportWire(loader);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            wire = null;
        }
        viewportWire = wire;
        userId = (Integer) UserHandle.class.getMethod("getIdentifier").invoke(Process.myUserHandle());
        this.log = log;
    }

    record Request(Context launcher, int taskId, IBinder token, String packageName, Rect originalBounds,
            long expiresAt, FreeformDock.Position dockPosition, Viewport viewport) {}

    private static final class Viewport {
        boolean captured;
        boolean active;
        boolean initialPlacement;
        boolean awaitVideoStop;
        long videoHandoffBy;
        long readyBy;
        long recoverBy;
        boolean recoveryExitAttempted;
        Rect visual;
    }

    private record Managed(Request request, FreeformControls controls) {}

    private record Entry(Request target, Managed previous) {}

    int expandedTaskId() {
        return managed == null ? -1 : managed.request.taskId;
    }

    record ClosingTask(int taskId, IBinder token, int expandedAtStart) {
        boolean matches(int[] running, int expanded) {
            return OverviewSwipe.useClosingTask(running, expanded, expandedAtStart, taskId);
        }
    }

    ClosingTask closingFullscreen(Object task, Context launcher) throws ReflectiveOperationException {
        if (managed == null || !eligible(task, launcher)
                || isSystemPrompt((ComponentName) platform.topActivity.get(task))) {
            return null;
        }
        Object token = platform.token.get(task);
        IBinder binder = token == null ? null : platform.binder(token);
        return binder == null ? null : new ClosingTask(platform.taskId.getInt(task), binder, expandedTaskId());
    }

    private record Docked(Request request, Rect windowBounds) {}

    private enum Action { MAXIMIZE, MINIMIZE, CLOSE, RESTORE, CREATE }

    private enum Drag { MOVE, LEFT, RIGHT }

    private record Change(Action action, Docked source, Docked target, long expiresAt, Runnable after) {}

    private static final class WindowDrag {
        final Request request;
        final Rect origin;
        final Rect safe;
        final Rect pending;
        final Rect submitted = new Rect();
        final Drag kind;
        final int portraitWidth;
        long expiresAt;
        boolean released;

        WindowDrag(Request request, Rect origin, Rect safe, Drag kind, int portraitWidth) {
            this.request = request;
            this.origin = origin;
            this.safe = safe;
            this.kind = kind;
            this.portraitWidth = portraitWidth;
            pending = new Rect(origin);
        }

        void move(int dx, int dy) {
            if (kind != Drag.MOVE) {
                Rect logical = request.originalBounds;
                boolean leftCorner = kind == Drag.LEFT;
                int availableWidth = leftCorner ? origin.right - safe.left : safe.right - origin.left;
                int width = DragPlacement.resizeFromCorner(origin.width(), logical.width(), logical.height(),
                        leftCorner ? -dx : dx, dy, portraitWidth, availableWidth, safe.bottom - origin.top);
                int height = Math.round((float) width * logical.height() / logical.width());
                int left = leftCorner ? origin.right - width : origin.left;
                pending.set(left, origin.top, left + width, origin.top + height);
                return;
            }
            int left = DragPlacement.clamp(origin.left + dx, safe.left, safe.right - origin.width());
            int top = DragPlacement.clamp(origin.top + dy, safe.top, safe.bottom - origin.height());
            pending.set(origin);
            pending.offsetTo(left, top);
        }
    }

    Request prepare(Context launcher, int taskId, IBinder expectedToken) {
        try {
            if (inFlight != null || change != null || windowDrag != null || !canOrganize(launcher)) {
                return null;
            }
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, taskId);
            pruneDocked(tasks);
            if (!canCreate(launcher, tasks, task)) {
                return null;
            }
            ComponentName top = (ComponentName) platform.topActivity.get(task);
            String packageName = top.getPackageName();
            Object token = platform.token.get(task);
            Rect bounds = platform.bounds(task);
            if (token == null || bounds.isEmpty()) {
                return null;
            }
            IBinder binder = platform.binder(token);
            if (binder == null || (expectedToken != null && !expectedToken.equals(binder))) {
                return null;
            }
            var viewport = new Viewport();
            Rect captured = viewportWire == null ? null : viewportWire.capture(binder, viewportOwner);
            if (captured != null && !captured.isEmpty()) {
                viewport.captured = true;
                viewport.awaitVideoStop = VLC_VIDEO.equals(top) && captured.width() > captured.height();
                bounds = captured;
                log.accept("VIEWPORT_CAPTURED task=" + taskId + " logical=" + bounds.toShortString());
            } else {
                log.accept("VIEWPORT_NATIVE_PATH task=" + taskId + " stage=capture");
            }
            Request request = new Request(launcher, taskId, binder, packageName, bounds,
                    SystemClock.uptimeMillis() + REQUEST_LIFETIME_MS, new FreeformDock.Position(), viewport);
            inFlight = new Entry(request, managed);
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
        if (inFlight != null && inFlight.target == request) {
            inFlight = null;
            stopViewport(request);
        }
    }

    private void apply(Request request) {
        if (inFlight == null || inFlight.target != request || SystemClock.uptimeMillis() >= request.expiresAt) {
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
            pruneDocked(tasks);
            if (change != null || managed != inFlight.previous || windowDrag != null
                    || !sameTask(task, request) || !canCreate(request.launcher, tasks, task)
                    || !request.packageName.equals(((ComponentName) platform.topActivity.get(task)).getPackageName())
                    || !isAtHomeOrOnTask(tasks, request)) {
                abandon(request);
                log.accept("FREEFORM_SKIPPED task=" + request.taskId + " reason=task_changed");
                return;
            }

            if (request.viewport.awaitVideoStop && !awaitVideoHandoff(request, task)) {
                return;
            }
            Rect bounds = initialBounds(request);
            if (bounds.isEmpty()) {
                abandon(request);
                log.accept("FREEFORM_SKIPPED task=" + request.taskId + " reason=display_bounds");
                return;
            }
            request.viewport.initialPlacement = true;
            expand(Action.CREATE, tasks, task, new Docked(request, bounds), bounds);
            inFlight = null; // The submitted transaction is now owned by change.
        } catch (ReflectiveOperationException | RuntimeException failure) {
            abandon(request);
            log.accept("FREEFORM_REQUEST_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private boolean awaitVideoHandoff(Request request, Object task) throws IllegalAccessException {
        if (!VLC_VIDEO.equals(platform.topActivity.get(task))) {
            abandon(request);
            return false;
        }
        long now = SystemClock.uptimeMillis();
        Viewport viewport = request.viewport;
        if (viewport.videoHandoffBy == 0) {
            viewport.videoHandoffBy = Math.min(now + VIDEO_HANDOFF_TIMEOUT_MS,
                    request.expiresAt - CONTROL_REFRESH_MS - VIDEO_HANDOFF_POLL_MS);
            log.accept("VIEWPORT_VIDEO_HANDOFF_WAIT task=" + request.taskId);
        }
        int result = viewportWire.send(ViewportWire.ENTRY_READY, request.token, null, viewportOwner);
        if (result == ViewportWire.APPLIED && now < viewport.videoHandoffBy) {
            log.accept("VIEWPORT_VIDEO_HANDOFF_STOPPED task=" + request.taskId);
            return true;
        }
        if (result == ViewportWire.BUSY && now + VIDEO_HANDOFF_POLL_MS < viewport.videoHandoffBy) {
            main.postDelayed(() -> apply(request), VIDEO_HANDOFF_POLL_MS);
        } else {
            log.accept("VIEWPORT_VIDEO_HANDOFF_SKIPPED task=" + request.taskId + " status=" + result);
            abandon(request);
        }
        return false;
    }

    private void attachControls(Request request, Object task) {
        releaseControls();
        try {
            managed = new Managed(request, new FreeformControls(request.launcher,
                    () -> focusWindow(request),
                    () -> leaveWindow(request, Action.MAXIMIZE),
                    () -> leaveWindow(request, Action.MINIMIZE),
                    () -> leaveWindow(request, Action.CLOSE),
                    dragCallbacks(request, Drag.MOVE),
                    dragCallbacks(request, Drag.LEFT), dragCallbacks(request, Drag.RIGHT)));
        } catch (RuntimeException failure) {
            stopViewport(request);
            releaseControls();
            clearAlwaysOnTop(task, request);
            log.accept("FREEFORM_CONTROLS_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    Request focusedWindow() {
        if (managed == null || change != null) {
            return null;
        }
        Request request = managed.request;
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (isOwnedFreeform(task, request) && platform.isVisible.getBoolean(task)
                    && platform.isFocused.getBoolean(task) && controlsAllowed(request.launcher, tasks)) {
                return request;
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_NAVIGATION_FOCUS_FAILED " + describe(failure));
        }
        return null;
    }

    private void focusWindow(Request request) {
        try {
            if (managed == null || managed.request != request || change != null
                    || !canOrganize(request.launcher)) {
                return;
            }
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (isOwnedFreeform(task, request) && platform.isVisible.getBoolean(task)
                    && !platform.isFocused.getBoolean(task) && controlsAllowed(request.launcher, tasks)) {
                platform.setFocusedTask.invoke(platform.service(), request.taskId);
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_CONTROL_FOCUS_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private boolean isOwnedFreeform(Object task, Request request) throws ReflectiveOperationException {
        return sameTask(task, request) && platform.mode(task) == FREEFORM;
    }

    boolean canRouteNavigation(Request request) {
        return managed != null && managed.request == request && change == null
                && request.viewport.active && managed.controls.isAttached();
    }

    void dockForOverview(Request request, Runnable showOverview) {
        if (leaveWindow(request, Action.MINIMIZE, () -> {
            if (screenAllowsControls(request.launcher)) {
                showOverview.run();
            }
        })) {
            log.accept("FREEFORM_NAVIGATION_RECENTS task=" + request.taskId);
        }
    }

    void shrinkForHome(Request request) {
        if (canRouteNavigation(request)) {
            cancelMove();
            shrinkForHome(request, SystemClock.uptimeMillis() + NAVIGATION_TIMEOUT_MS);
        }
    }

    private void shrinkForHome(Request request, long deadline) {
        if (!canRouteNavigation(request) || windowDrag != null) {
            return;
        }
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (!isOwnedFreeform(task, request) || !platform.isVisible.getBoolean(task)
                    || !controlsAllowed(request.launcher, tasks)) {
                return;
            }
            Rect display = new Rect();
            Rect safe = placementBounds(request, display);
            if (safe.isEmpty()) {
                return;
            }
            Rect logical = request.originalBounds;
            int portraitWidth = DragPlacement.portraitWidth(display.width(), display.height());
            int width = DragPlacement.fittingWidth(Math.round(portraitWidth * 0.28f),
                    logical.width(), logical.height(), safe.width(), safe.height());
            int height = Math.round((float) width * logical.height() / logical.width());
            Rect bounds = new Rect(safe.right - width, safe.top, safe.right, safe.top + height);
            int result = viewportWire.send(ViewportWire.PRESENT, request.token, bounds, viewportOwner,
                    managed.controls.pose(bounds));
            if (result == ViewportWire.APPLIED) {
                request.viewport.visual.set(bounds);
                main.post(refreshControls);
                log.accept("FREEFORM_NAVIGATION_HOME task=" + request.taskId + " bounds=" + bounds.toShortString());
            } else if (result == ViewportWire.BUSY && SystemClock.uptimeMillis() < deadline) {
                main.postDelayed(() -> shrinkForHome(request, deadline), MOVE_INTERVAL_MS);
            } else {
                log.accept("FREEFORM_NAVIGATION_HOME_REJECTED task=" + request.taskId + " status=" + result);
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_NAVIGATION_HOME_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private DragTouch.Callbacks dragCallbacks(Request request, Drag kind) {
        return new DragTouch.Callbacks() {
            @Override
            public boolean start() {
                return beginMove(request, kind);
            }

            @Override
            public void move(int dx, int dy) {
                if (windowDrag != null && windowDrag.request == request) {
                    windowDrag.move(dx, dy);
                    scheduleMove();
                }
            }

            @Override
            public void finish(int dx, int dy, boolean cancelled) {
                finishMove(request, dx, dy, cancelled);
            }
        };
    }

    private boolean beginMove(Request request, Drag kind) {
        if (managed == null || managed.request != request || windowDrag != null || change != null) {
            return false;
        }
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (!sameTask(task, request) || platform.mode(task) != FREEFORM
                    || !platform.isVisible.getBoolean(task) || !controlsAllowed(request.launcher, tasks)) {
                return false;
            }
            Rect safe = managed.controls.safeBounds();
            Rect bounds = visualBounds(request, task);
            if (safe.isEmpty() || bounds.isEmpty()) {
                return false;
            }
            Rect display = new Rect();
            safeBounds(request.launcher, display);
            windowDrag = new WindowDrag(request, bounds, safe, kind,
                    DragPlacement.portraitWidth(display.width(), display.height()));
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_MOVE_FAILED task=" + request.taskId + " " + describe(failure));
            return false;
        }
    }

    private void applyMove() {
        WindowDrag drag = windowDrag;
        if (drag == null) {
            return;
        }
        if (managed == null || managed.request != drag.request || change != null) {
            clearMove();
            return;
        }
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, drag.request.taskId);
            if (!sameTask(task, drag.request) || platform.mode(task) != FREEFORM
                    || !platform.isVisible.getBoolean(task) || !controlsAllowed(drag.request.launcher, tasks)
                    || !managed.controls.safeBounds().equals(drag.safe)) {
                cancelMove();
                return;
            }
            Rect current = platform.bounds(task);
            if (drag.kind == Drag.MOVE
                    && (current.width() != drag.origin.width() || current.height() != drag.origin.height())) {
                cancelMove();
                return;
            }
            if (!drag.submitted.isEmpty()) {
                if (!current.equals(drag.submitted)) {
                    if (SystemClock.uptimeMillis() < drag.expiresAt) {
                        scheduleMove();
                    } else {
                        log.accept("FREEFORM_MOVE_NOT_CONFIRMED task=" + drag.request.taskId
                                + " requested=" + drag.submitted.toShortString()
                                + " actual=" + current.toShortString());
                        cancelMove();
                    }
                    return;
                }
                drag.submitted.setEmpty();
                managed.controls.show(current);
                if (windowDrag != drag) {
                    return;
                }
            }
            if (!current.equals(drag.pending)) {
                Object transaction = platform.newTransaction.newInstance();
                platform.setBounds.invoke(transaction, platform.token.get(task), drag.pending);
                // Shell owns organized task surfaces and positions them through the transition.
                submit(transaction);
                drag.submitted.set(drag.pending);
                drag.expiresAt = SystemClock.uptimeMillis() + CHANGE_TIMEOUT_MS;
                scheduleMove();
            } else if (drag.released) {
                if (!current.equals(drag.origin)) {
                    log.accept((drag.kind == Drag.MOVE ? "FREEFORM_MOVED" : "FREEFORM_SCALED") + " task=" + drag.request.taskId
                            + " from=" + drag.origin.toShortString() + " to=" + current.toShortString());
                }
                clearMove();
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            cancelMove();
            log.accept("FREEFORM_MOVE_FAILED task=" + drag.request.taskId + " " + describe(failure));
        }
    }

    private void finishMove(Request request, int dx, int dy, boolean cancelled) {
        WindowDrag drag = windowDrag;
        if (drag == null || drag.request != request) {
            return;
        }
        if (cancelled) {
            clearMove();
        } else {
            drag.move(dx, dy);
            drag.released = true;
            scheduleMove();
        }
    }

    private void scheduleMove() {
        if (windowDrag != null && windowDrag.request.viewport.visual != null) {
            if (!frameScheduled) {
                frameScheduled = true;
                Choreographer.getInstance().postFrameCallback(presentFrame);
            }
            return;
        }
        if (!main.hasCallbacks(applyMove)) {
            main.postDelayed(applyMove, MOVE_INTERVAL_MS);
        }
    }

    private void presentMove() {
        WindowDrag drag = windowDrag;
        if (drag == null || managed == null || managed.request != drag.request || change != null) {
            clearMove();
            return;
        }
        Request request = drag.request;
        Rect visual = request.viewport.visual;
        if (visual == null || !managed.controls.isAttached()) {
            cancelMove();
            return;
        }
        if (!drag.pending.equals(visual)) {
            int result = viewportWire.send(ViewportWire.PRESENT, request.token, drag.pending, viewportOwner,
                    managed.controls.pose(drag.pending));
            if (result == ViewportWire.BUSY) {
                if (drag.expiresAt == 0) {
                    drag.expiresAt = SystemClock.uptimeMillis() + CHANGE_TIMEOUT_MS;
                }
                if (SystemClock.uptimeMillis() < drag.expiresAt) {
                    scheduleMove();
                    return;
                }
            }
            if (result != ViewportWire.APPLIED) {
                log.accept("VIEWPORT_FRAME_REJECTED task=" + request.taskId);
                cancelMove();
                return;
            }
            drag.expiresAt = 0;
            visual.set(drag.pending);
            try {
                managed.controls.afterDragFrame(visual);
            } catch (RuntimeException failure) {
                cancelMove();
                main.post(refreshControls);
                log.accept("FREEFORM_CONTROLS_FAILED task=" + request.taskId + " " + describe(failure));
                return;
            }
        }
        if (drag.released) {
            if (!visual.equals(drag.origin)) {
                log.accept((drag.kind == Drag.MOVE ? "FREEFORM_MOVED" : "FREEFORM_SCALED")
                        + " task=" + request.taskId + " from=" + drag.origin.toShortString()
                        + " to=" + visual.toShortString() + " logical=" + request.originalBounds.toShortString());
            }
            clearMove();
            main.post(refreshControls);
        }
    }

    private void cancelMove() {
        clearMove();
        if (managed != null) {
            managed.controls.cancelDrag();
        }
    }

    private void clearMove() {
        windowDrag = null;
        if (frameScheduled) {
            frameScheduled = false;
            Choreographer.getInstance().removeFrameCallback(presentFrame);
        }
        main.removeCallbacks(applyMove);
    }

    private void refreshControls() {
        main.removeCallbacks(refreshControls);
        if (managed == null && docked.isEmpty() && change == null) {
            if (dock != null) {
                dock.hide();
                dock = null;
            }
            return;
        }
        try {
            List<?> tasks = platform.tasks();
            if (!settleChange(tasks)) {
                main.postDelayed(refreshControls, CONTROL_REFRESH_MS);
                return;
            }
            pruneDocked(tasks);
            refreshExpanded(tasks);
            refreshDock(tasks);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            clearMove();
            if (managed != null) {
                managed.controls.hide();
            }
            if (dock != null) {
                dock.hide();
            }
            log.accept("FREEFORM_CONTROLS_FAILED " + describe(failure));
            main.postDelayed(refreshControls, CHANGE_TIMEOUT_MS);
            return;
        }
        if (managed != null || !docked.isEmpty() || change != null) {
            main.postDelayed(refreshControls, CONTROL_REFRESH_MS);
        }
    }

    private void refreshExpanded(List<?> tasks) throws ReflectiveOperationException {
        if (managed == null) {
            return;
        }
        Request request = managed.request;
        Object task = platform.find(tasks, request.taskId);
        if (!sameTask(task, request) || platform.mode(task) != FREEFORM) {
            releaseControls();
            stopViewport(request);
            clearAlwaysOnTop(task, request);
            return;
        }
        if (!platform.isVisible.getBoolean(task) || !controlsAllowed(request.launcher, tasks)) {
            clearMove();
            managed.controls.hide();
            return;
        }
        if (windowDrag != null) {
            return;
        }
        try {
            if (request.viewport.visual != null) {
                Viewport viewport = request.viewport;
                Rect safe = managed.controls.safeBounds();
                Rect visual = viewport.visual;
                Rect target = visual;
                if (!safe.isEmpty() && !safe.contains(visual)) {
                    Rect fitted = viewport.initialPlacement
                            ? initialBounds(request) : fitBounds(request.originalBounds, visual, safe);
                    if (!fitted.isEmpty()) {
                        target = fitted;
                    }
                }
                Rect actual = platform.bounds(task);
                boolean sizeDrift = actual.width() != request.originalBounds.width()
                        || actual.height() != request.originalBounds.height();
                long now = SystemClock.uptimeMillis();
                if (viewport.active && sizeDrift && viewport.recoverBy == 0) {
                    viewport.recoverBy = now + CHANGE_TIMEOUT_MS;
                    log.accept("VIEWPORT_SIZE_DRIFT task=" + request.taskId + " native=" + actual.toShortString()
                            + " logical=" + request.originalBounds.toShortString() + " visual=" + visual.toShortString());
                }
                boolean recovering = viewport.recoverBy != 0;
                if (!viewport.active || recovering || !target.equals(visual)) {
                    if (viewport.recoveryExitAttempted && sizeDrift) {
                        // A submitted exit normally reaches settleChange before this refresh.
                        // If Shell refused it, hand the task back without an orphan overlay.
                        releaseControls();
                        stopViewport(request);
                        clearAlwaysOnTop(task, request);
                        log.accept("VIEWPORT_RECOVERY_RELEASED task=" + request.taskId);
                        return;
                    }
                    int result = managed.controls.isAttached()
                            ? viewportWire.send(ViewportWire.PRESENT, request.token, target, viewportOwner,
                                    managed.controls.pose(target))
                            : viewportWire.send(ViewportWire.PRESENT, request.token, target, viewportOwner);
                    if (result != ViewportWire.APPLIED) {
                        if (recovering && now >= viewport.recoverBy && !viewport.recoveryExitAttempted) {
                            viewport.recoveryExitAttempted = true;
                            managed.controls.hide();
                            Action exit = platform.isFocused.getBoolean(task) ? Action.MAXIMIZE : Action.CLOSE;
                            boolean submitted = leaveWindow(request, exit, null);
                            log.accept("VIEWPORT_RECOVERY_EXIT task=" + request.taskId + " submitted=" + submitted);
                        } else if (!viewport.active && now >= viewport.readyBy) {
                            visual.set(target);
                            fallbackViewport(request, task);
                        }
                        return;
                    }
                    if (!viewport.active || recovering) {
                        log.accept((recovering ? "VIEWPORT_RECOVERED" : "VIEWPORT_ATTACHED") + " task=" + request.taskId
                                + " visual=" + target.toShortString());
                    }
                    visual.set(target);
                    viewport.active = true;
                    viewport.initialPlacement = false;
                    viewport.recoverBy = 0;
                    viewport.recoveryExitAttempted = false;
                }
            }
            // Persist the final composited frame in WindowManager so a relayout
            // keeps the overlay surfaces and their input windows at the same coordinates.
            if (managed.controls.show(visualBounds(request, task))) {
                log.accept("FREEFORM_CONTROLS_SHOWN task=" + request.taskId);
            }
        } catch (RuntimeException failure) {
            releaseControls();
            stopViewport(request);
            clearAlwaysOnTop(task, request);
            log.accept("FREEFORM_CONTROLS_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private void refreshDock(List<?> tasks) throws IllegalAccessException {
        if (docked.isEmpty()) {
            if (dock != null) {
                dock.hide();
                dock = null;
            }
            return;
        }
        Request sample = docked.values().iterator().next().request;
        if (!controlsAllowed(sample.launcher, tasks)) {
            if (dock != null) {
                dock.hide();
            }
            return;
        }
        if (dock == null) {
            dock = new FreeformDock(sample.launcher, this::restore, log);
        }
        var entries = new ArrayList<FreeformDock.Entry>();
        for (Docked item : docked.values()) {
            entries.add(new FreeformDock.Entry(item.request.taskId, item.request.packageName,
                    item.request.dockPosition));
        }
        dock.show(entries);
    }

    private void pruneDocked(List<?> tasks) throws ReflectiveOperationException {
        var iterator = docked.values().iterator();
        while (iterator.hasNext()) {
            Request request = iterator.next().request;
            Object task = platform.find(tasks, request.taskId);
            boolean fullscreen = sameTask(task, request) && platform.isRunning.getBoolean(task)
                    && platform.mode(task) == FULLSCREEN;
            boolean foreground = fullscreen && platform.isFocused.getBoolean(task) && platform.isVisible.getBoolean(task);
            if (!fullscreen || foreground) {
                if (foreground) {
                    log.accept("FREEFORM_DOCK_FOREGROUNDED task=" + request.taskId);
                }
                stopViewport(request);
                iterator.remove();
            }
        }
    }

    private boolean controlsAllowed(Context launcher, List<?> tasks) throws IllegalAccessException {
        if (!screenAllowsControls(launcher)) {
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

    private void leaveWindow(Request request, Action action) {
        leaveWindow(request, action, null);
    }

    private boolean leaveWindow(Request request, Action action, Runnable after) {
        if (managed == null || managed.request != request || change != null) {
            return false;
        }
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (!canOrganize(request.launcher) || !controlsAllowed(request.launcher, tasks)
                    || !isOwnedFreeform(task, request)
                    || !platform.isVisible.getBoolean(task)) {
                return false;
            }
            Object transaction = platform.newTransaction.newInstance();
            var source = new Docked(request, visualBounds(request, task));
            setTaskMode(transaction, task, FULLSCREEN, null, action == Action.MAXIMIZE);
            startChange(action, source, null, transaction, after);
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_" + action + "_FAILED task=" + request.taskId + " " + describe(failure));
            return false;
        }
    }

    private void restore(int taskId) {
        Docked target = docked.get(taskId);
        if (target == null || change != null || inFlight != null) {
            return;
        }
        Request request = target.request;
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, taskId);
            if (!canOrganize(request.launcher) || !controlsAllowed(request.launcher, tasks)
                    || !sameTask(task, request) || !eligible(task, request.launcher) || !canExchange(tasks)) {
                return;
            }
            Rect bounds = restoredBounds(target);
            if (bounds.isEmpty()) {
                return;
            }
            expand(Action.RESTORE, tasks, task, target, bounds);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_RESTORE_FAILED task=" + taskId + " " + describe(failure));
        }
    }

    private void expand(Action action, List<?> tasks, Object task, Docked target, Rect bounds)
            throws ReflectiveOperationException {
        Object transaction = platform.newTransaction.newInstance();
        Docked source = null;
        if (managed != null) {
            Request previous = managed.request;
            Object oldTask = platform.find(tasks, previous.taskId);
            source = new Docked(previous, visualBounds(previous, oldTask));
            setTaskMode(transaction, oldTask, FULLSCREEN, null, false);
        }
        setFreeform(transaction, task, target.request, bounds);
        startChange(action, source, target, transaction, null);
    }

    private void startChange(Action action, Docked source, Docked target, Object transaction, Runnable after)
            throws ReflectiveOperationException {
        submit(transaction);
        cancelMove();
        change = new Change(action, source, target, SystemClock.uptimeMillis() + CHANGE_TIMEOUT_MS, after);
        main.post(refreshControls);
        int taskId = target == null ? source.request.taskId : target.request.taskId;
        log.accept("FREEFORM_" + action + "_REQUEST task=" + taskId);
    }

    private boolean settleChange(List<?> tasks) throws ReflectiveOperationException {
        Change pending = change;
        if (pending == null) {
            return true;
        }
        Docked source = pending.source;
        Docked target = pending.target;
        Object oldTask = source == null ? null : platform.find(tasks, source.request.taskId);
        Object newTask = target == null ? null : platform.find(tasks, target.request.taskId);
        boolean oldValid = source != null && sameTask(oldTask, source.request);
        boolean targetValid = target != null && sameTask(newTask, target.request);
        boolean oldFullscreen = oldValid && platform.mode(oldTask) == FULLSCREEN;
        boolean docking = pending.action == Action.MINIMIZE || target != null;
        boolean sourceSettled = oldFullscreen && (!docking || !platform.isFocused.getBoolean(oldTask));
        boolean targetFreeform = targetValid && platform.mode(newTask) == FREEFORM;
        if ((!oldValid || sourceSettled) && (target == null || targetFreeform)) {
            change = null;
            releaseControls();
            if (oldFullscreen && docking) {
                docked.put(source.request.taskId, source);
                if (target != null) {
                    log.accept("FREEFORM_MINIMIZED task=" + source.request.taskId + " next=" + target.request.taskId);
                }
            } else if (source != null) {
                stopViewport(source.request);
            }
            if (targetFreeform) {
                docked.remove(target.request.taskId);
                attachControls(target.request, newTask);
            }
            log.accept(switch (pending.action) {
                case MAXIMIZE -> "FREEFORM_MAXIMIZED task=" + source.request.taskId;
                case MINIMIZE -> "FREEFORM_MINIMIZED task=" + source.request.taskId;
                case CLOSE -> "FREEFORM_CLOSED task=" + source.request.taskId;
                case RESTORE -> "FREEFORM_RESTORED task=" + target.request.taskId;
                case CREATE -> "FREEFORM_ENTERED task=" + target.request.taskId
                        + " bounds=" + platform.bounds(newTask).toShortString()
                        + " alwaysOnTop=" + platform.alwaysOnTop(newTask);
            });
            if (pending.after != null) {
                main.post(pending.after);
            }
            return true;
        }
        if (SystemClock.uptimeMillis() < pending.expiresAt) {
            return false;
        }
        change = null;
        log.accept("FREEFORM_" + pending.action + "_NOT_CONFIRMED");
        if (target != null && targetFreeform && oldValid) {
            Object rollback = platform.newTransaction.newInstance();
            setTaskMode(rollback, newTask, FULLSCREEN, null, false);
            submit(rollback);
        }
        if (pending.action == Action.CREATE) {
            stopViewport(target.request);
        }
        if (target != null && oldFullscreen) {
            docked.put(source.request.taskId, source);
            releaseControls();
            Object rollback = platform.newTransaction.newInstance();
            Rect bounds = restoredBounds(source);
            if (!bounds.isEmpty()) {
                setFreeform(rollback, oldTask, source.request, bounds);
                startChange(Action.RESTORE, null, source, rollback, null);
                return false;
            }
        }
        return true;
    }

    private void setFreeform(Object transaction, Object task, Request request, Rect visual)
            throws ReflectiveOperationException {
        if (request.viewport.captured
                && viewportWire.send(ViewportWire.START, request.token, visual, viewportOwner)
                == ViewportWire.APPLIED) {
            request.viewport.visual = new Rect(visual);
            request.viewport.active = false;
            request.viewport.recoverBy = 0;
            request.viewport.recoveryExitAttempted = false;
            request.viewport.readyBy = SystemClock.uptimeMillis() + CHANGE_TIMEOUT_MS;
            log.accept("VIEWPORT_REQUEST task=" + request.taskId
                    + " logical=" + request.originalBounds.toShortString() + " visual=" + visual.toShortString());
            setTaskMode(transaction, task, FREEFORM, request.originalBounds, true);
        } else {
            if (request.viewport.captured) {
                log.accept("VIEWPORT_NATIVE_PATH task=" + request.taskId + " stage=start");
            }
            stopViewport(request);
            setTaskMode(transaction, task, FREEFORM, visual, true);
        }
    }

    private Rect visualBounds(Request request, Object task) throws ReflectiveOperationException {
        return request.viewport.visual == null ? platform.bounds(task) : new Rect(request.viewport.visual);
    }

    private void stopViewport(Request request) {
        if (request.viewport.captured) {
            viewportWire.send(ViewportWire.STOP, request.token, null, viewportOwner);
            request.viewport.captured = false;
            request.viewport.active = false;
            request.viewport.visual = null;
        }
    }

    private void fallbackViewport(Request request, Object task) {
        Rect bounds = new Rect(request.viewport.visual);
        stopViewport(request);
        try {
            Object transaction = platform.newTransaction.newInstance();
            platform.setBounds.invoke(transaction, platform.token.get(task), bounds);
            submit(transaction);
            log.accept("VIEWPORT_NATIVE_FALLBACK task=" + request.taskId);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("VIEWPORT_FALLBACK_FAILED task=" + request.taskId + " " + describe(failure));
        }
        attachControls(request, task);
    }

    private void setTaskMode(Object transaction, Object task, int mode, Rect bounds, boolean toFront)
            throws ReflectiveOperationException {
        Object token = platform.token.get(task);
        platform.setAlwaysOnTop.invoke(transaction, token, mode == FREEFORM);
        platform.setWindowingMode.invoke(transaction, token, mode);
        platform.setBounds.invoke(transaction, token, bounds);
        platform.reorder.invoke(transaction, token, toFront);
    }

    private void submit(Object transaction) throws ReflectiveOperationException {
        platform.startTransition.invoke(platform.newOrganizer.newInstance(), TRANSIT_CHANGE, transaction);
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
        clearMove();
        if (managed != null) {
            managed.controls.hide();
            managed = null;
        }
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

    private boolean canCreate(Context launcher, List<?> tasks, Object task) throws ReflectiveOperationException {
        if (!eligible(task, launcher) || !controlsAllowed(launcher, tasks)) {
            return false;
        }
        String candidate = ((ComponentName) platform.topActivity.get(task)).getPackageName();
        if (docked.size() + (managed == null ? 0 : 1) >= MAX_MANAGED_APPS
                || (managed != null && managed.request.packageName.equals(candidate))) {
            return false;
        }
        for (Docked entry : docked.values()) {
            if (entry.request.packageName.equals(candidate)) {
                return false;
            }
        }
        return canExchange(tasks);
    }

    private boolean canExchange(List<?> tasks) throws ReflectiveOperationException {
        boolean foundExpanded = false;
        for (Object task : tasks) {
            if (platform.displayId.getInt(task) == DEFAULT_DISPLAY && platform.isRunning.getBoolean(task)
                    && platform.mode(task) == FREEFORM) {
                if (managed == null || !sameTask(task, managed.request)) {
                    return false;
                }
                foundExpanded = true;
            }
        }
        return managed == null || foundExpanded;
    }

    private boolean sameTask(Object task, Request request) throws ReflectiveOperationException {
        Object token = task == null ? null : platform.token.get(task);
        return token != null && request.token.equals(platform.binder(token));
    }

    private boolean isAtHomeOrOnTask(List<?> tasks, Request request) throws ReflectiveOperationException {
        for (Object task : tasks) {
            // An always-on-top floating task can precede the underlying Home or fullscreen task.
            if (managed != null && sameTask(task, managed.request)) {
                continue;
            }
            ComponentName top = (ComponentName) platform.topActivity.get(task);
            return sameTask(task, request)
                    || top != null && request.launcher.getPackageName().equals(top.getPackageName());
        }
        return false;
    }

    private Rect initialBounds(Request request) {
        Rect display = new Rect();
        Rect safe = placementBounds(request, display);
        if (safe.isEmpty()) {
            return new Rect();
        }
        int preferredWidth = Math.round(DragPlacement.portraitWidth(display.width(), display.height()) * 0.56f);
        int width = DragPlacement.fittingWidth(preferredWidth,
                request.originalBounds.width(), request.originalBounds.height(), safe.width(), safe.height());
        int height = Math.round((float) width * request.originalBounds.height() / request.originalBounds.width());
        int left = safe.left + (safe.width() - width) / 2;
        int top = safe.top + (safe.height() - height) / 2;
        return new Rect(left, top, left + width, top + height);
    }

    private Rect restoredBounds(Docked item) {
        Rect safe = placementBounds(item.request, new Rect());
        return fitBounds(item.request.originalBounds, item.windowBounds, safe);
    }

    private Rect placementBounds(Request request, Rect display) {
        Rect safe = safeBounds(request.launcher, display);
        if (!safe.isEmpty()) {
            FreeformControls.reserveCornerSpace(safe, request.launcher.getResources().getDisplayMetrics().density);
        }
        return safe;
    }

    private Rect fitBounds(Rect logical, Rect previous, Rect safe) {
        if (safe.isEmpty() || previous.isEmpty()) {
            return new Rect();
        }
        int width = DragPlacement.fittingWidth(previous.width(), logical.width(), logical.height(),
                safe.width(), safe.height());
        int height = Math.round((float) width * logical.height() / logical.width());
        int left = Math.max(safe.left, Math.min(previous.left, safe.right - width));
        int top = Math.max(safe.top, Math.min(previous.top, safe.bottom - height));
        return new Rect(left, top, left + width, top + height);
    }

    private Rect safeBounds(Context launcher, Rect displayBounds) {
        DisplayManager displays = launcher.getSystemService(DisplayManager.class);
        Display display = displays == null ? null : displays.getDisplay(DEFAULT_DISPLAY);
        if (display == null) {
            return new Rect();
        }
        Context windowContext = launcher.createWindowContext(display,
                WindowManager.LayoutParams.TYPE_APPLICATION, null);
        WindowMetrics metrics = windowContext.getSystemService(WindowManager.class).getMaximumWindowMetrics();
        displayBounds.set(metrics.getBounds());
        return FreeformControls.safeBounds(metrics);
    }

    private static String describe(Throwable failure) {
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }

    private record Platform(Method getService, Method getTasks, Method isInLockTaskMode, Method setFocusedTask,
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
                    service.getMethod("isInLockTaskMode"), service.getMethod("setFocusedTask", int.class),
                    task.getField("taskId"), task.getField("token"),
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
