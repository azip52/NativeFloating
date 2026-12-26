package io.github.azip52.nativefloating;

import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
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
import android.view.Choreographer;
import android.view.WindowManager;
import android.view.WindowMetrics;

import io.github.azip52.nativefloating.WindowDrag.Drag;
import io.github.azip52.nativefloating.TaskChange.Action;
import io.github.azip52.nativefloating.TaskChange.State;
import io.github.azip52.nativefloating.TaskChange.Step;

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
    private static final int MAX_MANAGED_APPS = 3;
    private static final long REQUEST_LIFETIME_MS = 3_000;
    private static final long CONTROL_REFRESH_MS = 250;
    private static final long NAVIGATION_RETRY_MS = 32;
    private static final long CHANGE_WATCHDOG_MS = 96;
    private static final long NAVIGATION_TIMEOUT_MS = 1_000;
    private static final long CHANGE_TIMEOUT_MS = 2_000;
    private static final String FEATURE_FREEFORM = "android.software.freeform_window_management";
    private static final String MANAGE_TASKS = "android.permission.MANAGE_ACTIVITY_TASKS";
    private static final ComponentName VLC_VIDEO =
            new ComponentName("org.videolan.vlc", "org.videolan.vlc.gui.video.VideoPlayerActivity");

    private final TaskPlatform platform;
    private final ViewportWire viewportWire;
    private long nextChangeId;
    private final int userId;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<String> log;
    private final Runnable refreshControls = this::refreshControls;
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
        platform = TaskPlatform.resolve(loader);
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
        final ViewportWire.Client client;
        int retirement;

        Viewport(ViewportWire.Client client) {
            this.client = client;
        }
        boolean active;
        boolean drawing;
        boolean republish;
        long recoverBy;
        boolean recoveryExitAttempted;
        Rect visual;
    }

    private record Managed(Request request, FreeformControls controls) {}

    private record Entry(Request target, Managed previous, MediaHandoff handoff, Runnable check) {}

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
                || isSystemPrompt((ComponentName) platform.topActivity().get(task))) {
            return null;
        }
        Object token = platform.token().get(task);
        IBinder binder = token == null ? null : platform.binder(token);
        return binder == null ? null : new ClosingTask(platform.taskId().getInt(task), binder, expandedTaskId());
    }

    private record Docked(Request request, Rect windowBounds) {}

    private record Change(TaskChange operation, Docked source, Docked target, Runnable after, Managed prepared) {}

    // Read only, once per candidate. Do not prune the dock or acquire a viewport during a swipe.
    boolean canPreview(Context launcher, int taskId) throws ReflectiveOperationException {
        if (viewportWire == null || userId != 0 || !available(launcher)) return false;
        List<?> tasks = platform.tasks();
        Object task = platform.find(tasks, taskId);
        return canCreate(launcher, tasks, task);
    }

    private boolean available(Context launcher) throws ReflectiveOperationException {
        return inFlight == null && change == null && windowDrag == null && canOrganize(launcher);
    }

    Request prepare(Context launcher, int taskId, IBinder expectedToken) {
        try {
            if (!available(launcher)) {
                return null;
            }
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, taskId);
            pruneDocked(tasks);
            if (!canCreate(launcher, tasks, task)) {
                return null;
            }
            ComponentName top = (ComponentName) platform.topActivity().get(task);
            String packageName = top.getPackageName();
            Object token = platform.token().get(task);
            Rect bounds = platform.bounds(task);
            if (token == null || bounds.isEmpty()) {
                return null;
            }
            IBinder binder = platform.binder(token);
            if (binder == null || (expectedToken != null && !expectedToken.equals(binder))) {
                return null;
            }
            if (viewportWire == null || userId != 0) {
                log.accept("VIEWPORT_UNAVAILABLE task=" + taskId);
                return null;
            }
            var viewport = new Viewport(new ViewportWire.Client(this::onViewportReady));
            Rect captured = viewportWire.capture(binder, viewport.client);
            if (captured == null || captured.isEmpty()) {
                // A lost CAPTURE reply may still have created a lease. Only this owner can release it.
                viewportWire.send(ViewportWire.STOP, binder, null, viewport.client);
                log.accept("VIEWPORT_CAPTURE_SKIPPED task=" + taskId);
                return null;
            }
            log.accept("VIEWPORT_CAPTURED task=" + taskId + " logical=" + captured.toShortString());
            Request request = new Request(launcher, taskId, binder, packageName, captured,
                    SystemClock.uptimeMillis() + REQUEST_LIFETIME_MS, new FreeformDock.Position(), viewport);
            MediaHandoff media = VLC_VIDEO.equals(top) && captured.width() > captured.height()
                    ? new MediaHandoff(request.expiresAt) : null;
            inFlight = new Entry(request, managed, media, () -> apply(request));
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
            main.removeCallbacks(inFlight.check);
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
                    || !request.packageName.equals(((ComponentName) platform.topActivity().get(task)).getPackageName())
                    || !isAtHomeOrOnTask(tasks, request)) {
                abandon(request);
                log.accept("FREEFORM_SKIPPED task=" + request.taskId + " reason=task_changed");
                return;
            }

            main.removeCallbacks(inFlight.check);
            if (inFlight.handoff != null && !awaitVideoHandoff(request, task)) {
                return;
            }
            Rect bounds = initialBounds(request);
            if (bounds.isEmpty()) {
                abandon(request);
                log.accept("FREEFORM_SKIPPED task=" + request.taskId + " reason=display_bounds");
                return;
            }
            expand(Action.CREATE, tasks, task, new Docked(request, bounds), bounds);
            inFlight = null; // The submitted transaction is now owned by change.
        } catch (ReflectiveOperationException | RuntimeException failure) {
            abandon(request);
            log.accept("FREEFORM_REQUEST_FAILED task=" + request.taskId + " " + describe(failure));
        }
    }

    private boolean awaitVideoHandoff(Request request, Object task) throws IllegalAccessException {
        MediaHandoff media = inFlight.handoff;
        boolean same = VLC_VIDEO.equals(platform.topActivity().get(task));
        if (!media.waiting()) log.accept("VIEWPORT_VIDEO_HANDOFF_WAIT task=" + request.taskId);
        int status = same ? viewportWire.send(ViewportWire.ENTRY_READY, request.token, null, request.viewport.client)
                : ViewportWire.REJECTED;
        long now = SystemClock.uptimeMillis();
        switch (media.observe(now, same, status == ViewportWire.APPLIED,
                status == ViewportWire.BUSY || status == ViewportWire.UNKNOWN)) {
            case ENTER -> {
                log.accept("VIEWPORT_VIDEO_HANDOFF_STOPPED task=" + request.taskId);
                return true;
            }
            case WAIT -> main.postAtTime(inFlight.check, Math.min(media.deadline(), now + CHANGE_WATCHDOG_MS));
            case CANCEL -> {
                log.accept("VIEWPORT_VIDEO_HANDOFF_SKIPPED task=" + request.taskId + " status=" + status);
                abandon(request);
            }
        }
        return false;
    }

    private Managed controlsFor(Request request) {
        return new Managed(request, new FreeformControls(request.launcher,
                () -> focusWindow(request),
                () -> leaveWindow(request, Action.MAXIMIZE),
                () -> leaveWindow(request, Action.MINIMIZE),
                () -> leaveWindow(request, Action.CLOSE),
                dragCallbacks(request, Drag.MOVE),
                dragCallbacks(request, Drag.LEFT), dragCallbacks(request, Drag.RIGHT)));
    }

    // Translation needs just a transaction. Any change to the control buffer joins its WM redraw.
    private int present(Managed window, Rect bounds) {
        Request request = window.request;
        Viewport view = request.viewport;
        FreeformControls controls = window.controls;
        ViewportWire.Chrome chrome = controls.pose(bounds);
        if (chrome == null && controls.isAttached()) return ViewportWire.BUSY;
        if (view.drawing) {
            int status = viewportWire.send(ViewportWire.FRAME_READY, request.token, null, view.client);
            if (status == ViewportWire.BUSY || status == ViewportWire.UNKNOWN) return ViewportWire.BUSY;
            view.drawing = false;
            if (status == ViewportWire.APPLIED) return status;
            controls.retryDraw();
            return ViewportWire.BUSY;
        }
        int result = viewportWire.send(ViewportWire.PRESENT, request.token, bounds, view.client, chrome);
        if (result != ViewportWire.DRAW_PENDING) return result;
        controls.draw(bounds);
        if (view.active) return ViewportWire.APPLIED;
        view.drawing = true;
        return ViewportWire.BUSY;
    }

    Request focusedWindow() {
        if (managed == null || change != null) {
            return null;
        }
        Request request = managed.request;
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (isOwnedFreeform(task, request) && platform.isVisible().getBoolean(task)
                    && platform.isFocused().getBoolean(task) && controlsAllowed(request.launcher, tasks)) {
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
            if (isOwnedFreeform(task, request) && platform.isVisible().getBoolean(task)
                    && !platform.isFocused().getBoolean(task) && controlsAllowed(request.launcher, tasks)) {
                platform.setFocusedTask().invoke(platform.service(), request.taskId);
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
            shrinkForHome(request, request.viewport.client.generation, SystemClock.uptimeMillis() + NAVIGATION_TIMEOUT_MS);
        }
    }

    private void shrinkForHome(Request request, long generation, long deadline) {
        if (generation != request.viewport.client.generation || !canRouteNavigation(request) || windowDrag != null) {
            return;
        }
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (!isOwnedFreeform(task, request) || !platform.isVisible().getBoolean(task)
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
            int result = present(managed, bounds);
            if (result == ViewportWire.APPLIED) {
                request.viewport.visual.set(bounds);
                main.post(refreshControls);
                log.accept("FREEFORM_NAVIGATION_HOME task=" + request.taskId + " bounds=" + bounds.toShortString());
            } else if (result == ViewportWire.BUSY && SystemClock.uptimeMillis() < deadline) {
                main.postDelayed(() -> shrinkForHome(request, generation, deadline), NAVIGATION_RETRY_MS);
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
                    || !platform.isVisible().getBoolean(task) || !controlsAllowed(request.launcher, tasks)) {
                return false;
            }
            Rect safe = managed.controls.safeBounds();
            Rect bounds = visualBounds(request);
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

    private void finishMove(Request request, int dx, int dy, boolean cancelled) {
        WindowDrag drag = windowDrag;
        if (drag == null || drag.request != request) {
            return;
        }
        if (cancelled) {
            clearMove();
            main.post(refreshControls);
        } else {
            drag.move(dx, dy);
            drag.released = true;
            scheduleMove();
        }
    }

    private void scheduleMove() {
        if (windowDrag != null && !frameScheduled) {
            frameScheduled = true;
            Choreographer.getInstance().postFrameCallback(presentFrame);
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
            int result;
            try {
                result = present(managed, drag.pending);
            } catch (RuntimeException failure) {
                cancelMove();
                main.post(refreshControls);
                log.accept("FREEFORM_CONTROLS_FAILED task=" + request.taskId + " " + describe(failure));
                return;
            }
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
                main.postDelayed(refreshControls, CHANGE_WATCHDOG_MS);
                return;
            }
            pruneDocked(tasks);
            refreshExpanded(tasks);
            refreshDock(tasks);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            clearMove();
            if (change != null) {
                TaskChange op = change.operation;
                Step step = op.observe(State.UNKNOWN, State.UNKNOWN, SystemClock.uptimeMillis());
                if (step == Step.RELEASE || step == Step.ROLLBACK) {
                    reconcile(change, State.UNKNOWN, State.UNKNOWN);
                }
            }
            if (managed != null) {
                managed.controls.hide();
            }
            if (dock != null) {
                dock.hide();
            }
            log.accept("FREEFORM_CONTROLS_FAILED " + describe(failure));
            main.postDelayed(refreshControls, change != null ? CHANGE_WATCHDOG_MS : CONTROL_REFRESH_MS);
            return;
        }
        if (managed != null || !docked.isEmpty() || change != null) {
            boolean settling = change != null || managed != null && managed.request.viewport.recoverBy != 0;
            main.postDelayed(refreshControls, settling ? CHANGE_WATCHDOG_MS : CONTROL_REFRESH_MS);
        }
    }

    private void refreshExpanded(List<?> tasks) throws ReflectiveOperationException {
        if (managed == null) {
            return;
        }
        Request request = managed.request;
        Object task = platform.find(tasks, request.taskId);
        if (task == null && stateOf(null, request) == State.UNKNOWN) {
            clearMove();
            managed.controls.hide();
            return;
        }
        if (!sameTask(task, request) || platform.mode(task) != FREEFORM) {
            releaseControls();
            stopViewport(request);
            clearAlwaysOnTop(task, request);
            return;
        }
        if (!platform.isVisible().getBoolean(task) || !controlsAllowed(request.launcher, tasks)) {
            clearMove();
            managed.controls.hide();
            return;
        }
        if (windowDrag != null) {
            if (windowDrag.safe.equals(managed.controls.safeBounds())) return;
            cancelMove();
        }
        try {
            if (request.viewport.visual == null) throw new IllegalStateException("Missing viewport");
            Viewport viewport = request.viewport;
            Rect safe = managed.controls.safeBounds();
            Rect visual = viewport.visual;
            Rect target = visual;
            if (!safe.isEmpty() && !safe.contains(visual)) {
                Rect fitted = fitBounds(request.originalBounds, visual, safe);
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
            if (!viewport.active || viewport.republish || recovering || !target.equals(visual)) {
                if (viewport.recoveryExitAttempted && sizeDrift) {
                    // A submitted exit normally reaches settleChange before this refresh.
                    // If Shell refused it, hand the task back without an orphan overlay.
                    releaseControls();
                    stopViewport(request);
                    clearAlwaysOnTop(task, request);
                    log.accept("VIEWPORT_RECOVERY_RELEASED task=" + request.taskId);
                    return;
                }
                int result = present(managed, target);
                if (result != ViewportWire.APPLIED) {
                    if (recovering && now >= viewport.recoverBy && !viewport.recoveryExitAttempted) {
                        viewport.recoveryExitAttempted = true;
                        managed.controls.hide();
                        Action exit = platform.isFocused().getBoolean(task) ? Action.MAXIMIZE : Action.CLOSE;
                        boolean submitted = leaveWindow(request, exit, null);
                        log.accept("VIEWPORT_RECOVERY_EXIT task=" + request.taskId + " submitted=" + submitted);
                    } else if (!viewport.active && viewport.recoverBy == 0) {
                        viewport.recoverBy = now + CHANGE_TIMEOUT_MS;
                    }
                    return;
                }
                if (!viewport.active || recovering) {
                    log.accept((recovering ? "VIEWPORT_RECOVERED" : "VIEWPORT_ATTACHED") + " task=" + request.taskId
                            + " visual=" + target.toShortString());
                }
                visual.set(target);
                viewport.active = true;
                viewport.republish = false;
                viewport.recoverBy = 0;
                viewport.recoveryExitAttempted = false;
            }
            // Persist the final composited frame in WindowManager so a relayout
            // keeps the overlay surfaces and their input windows at the same coordinates.
            if (managed.controls.show(visualBounds(request))) {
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
            if (task == null && stateOf(null, request) == State.UNKNOWN) continue;
            boolean fullscreen = sameTask(task, request) && platform.isRunning().getBoolean(task)
                    && platform.mode(task) == FULLSCREEN;
            boolean foreground = fullscreen && platform.isFocused().getBoolean(task) && platform.isVisible().getBoolean(task);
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
            if (!platform.isFocused().getBoolean(task)) {
                continue;
            }
            if (platform.userId().getInt(task) != userId) {
                return false;
            }
            ComponentName activity = (ComponentName) platform.topActivity().get(task);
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
        if (managed == null || managed.request != request || change != null || windowDrag != null) {
            return false;
        }
        try {
            List<?> tasks = platform.tasks();
            Object task = platform.find(tasks, request.taskId);
            if (!canOrganize(request.launcher) || !controlsAllowed(request.launcher, tasks)
                    || !isOwnedFreeform(task, request)
                    || !platform.isVisible().getBoolean(task)) {
                return false;
            }
            Object transaction = platform.newTransaction().newInstance();
            var source = new Docked(request, visualBounds(request));
            setTaskMode(transaction, task, FULLSCREEN, null, action == Action.MAXIMIZE);
            startChange(action, source, null, transaction, after, null, null);
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_" + action + "_FAILED task=" + request.taskId + " " + describe(failure));
            return false;
        }
    }

    private void restore(int taskId) {
        Docked target = docked.get(taskId);
        if (target == null || change != null || inFlight != null || windowDrag != null) {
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
        Object transaction = platform.newTransaction().newInstance();
        Docked source = null;
        if (managed != null) {
            Request previous = managed.request;
            Object oldTask = platform.find(tasks, previous.taskId);
            source = new Docked(previous, visualBounds(previous));
            setTaskMode(transaction, oldTask, FULLSCREEN, null, false);
        }
        startChange(action, source, target, transaction, null, task, bounds);
    }

    private void startChange(Action action, Docked source, Docked target, Object transaction, Runnable after,
            Object task, Rect bounds) {
        var operation = new TaskChange(++nextChangeId, action, SystemClock.uptimeMillis() + CHANGE_TIMEOUT_MS);
        Managed prepared = target == null ? null : controlsFor(target.request);
        change = new Change(operation, source, target, after, prepared);
        int taskId = target == null ? source.request.taskId : target.request.taskId;
        try {
            cancelMove();
            if (target != null) setFreeform(transaction, task, target.request, bounds, operation.id);
            // Retire the old input windows before Shell can move the task away from them.
            // Keep managed until reconciliation, so a refused WCT can reattach its controls.
            if (source != null && managed != null) {
                viewportWire.send(action == Action.MAXIMIZE ? ViewportWire.PREPARE_MAXIMIZE : ViewportWire.PREPARE_EXIT,
                        source.request.token, null,
                        source.request.viewport.client);
                managed.controls.hide();
            }
            submit(transaction);
            log.accept("FREEFORM_" + action + "_REQUEST task=" + taskId + " op=" + operation.id);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            // A remote failure can follow an accepted WCT. Keep both tokens until we observe the result.
            log.accept("FREEFORM_SUBMIT_UNCERTAIN op=" + operation.id + " " + describe(failure));
        } finally {
            main.post(refreshControls);
        }
    }

    private void onViewportReady(ViewportWire.Client client, long generation) {
        main.post(() -> {
            if (generation != client.generation) return;
            if (generation == 0 && inFlight != null && inFlight.target.viewport.client == client
                    && inFlight.handoff != null && inFlight.handoff.waiting()) {
                log.accept("VIEWPORT_VIDEO_HANDOFF_WAKE task=" + inFlight.target.taskId);
                inFlight.check.run();
                return;
            }
            Change pending = change;
            if (pending == null && managed != null && managed.request.viewport.client == client) {
                managed.request.viewport.republish = true;
                if (windowDrag == null) {
                    refreshControls();
                }
                return;
            }
            if (pending != null && !pending.operation.rollingBack() && pending.target != null
                    && pending.target.request.viewport.client == client) {
                log.accept("VIEWPORT_WAKE op=" + pending.operation.id);
                refreshControls();
            }
        });
    }

    private State stateOf(Object task, Request request) throws ReflectiveOperationException {
        if (request == null) return State.NONE;
        if (task == null) {
            int status = viewportWire.send(ViewportWire.PROBE, request.token, null, request.viewport.client);
            return status == ViewportWire.GONE ? State.GONE : State.UNKNOWN;
        }
        if (!sameTask(task, request) || !platform.isRunning().getBoolean(task)) return State.GONE;
        if (platform.userId().getInt(task) != userId || platform.displayId().getInt(task) != DEFAULT_DISPLAY) {
            return State.EXTERNAL;
        }
        int mode = platform.mode(task);
        if (mode == FREEFORM) return State.FLOATING;
        if (mode != FULLSCREEN) return State.EXTERNAL;
        return platform.isFocused().getBoolean(task) ? State.FOREGROUND : State.BACKGROUND;
    }

    private boolean settleChange(List<?> tasks) throws ReflectiveOperationException {
        Change pending = change;
        if (pending == null) return true;
        TaskChange op = pending.operation;
        Request source = pending.source == null ? null : pending.source.request;
        Request target = pending.target == null ? null : pending.target.request;
        Object oldTask = source == null ? null : platform.find(tasks, source.taskId);
        Object newTask = target == null ? null : platform.find(tasks, target.taskId);
        State oldState = stateOf(oldTask, source);
        State newState = stateOf(newTask, target);
        Step next = op.observe(oldState, newState, SystemClock.uptimeMillis());
        if (next == Step.WAIT) return false;
        if (next == Step.ROLLBACK) {
            rollback(pending, oldTask, newTask, oldState, newState);
            return false;
        }
        if (op.rollingBack() || next == Step.RELEASE) {
            reconcile(pending, oldState, newState);
            return true;
        }
        if (next == Step.PRESENT) {
            if (op.markModeConfirmed()) log.accept("FREEFORM_MODE_CONFIRMED task=" + target.taskId + " op=" + op.id);
            if (!platform.isVisible().getBoolean(newTask) || !controlsAllowed(target.launcher, tasks)) return false;
            Viewport view = target.viewport;
            if (view.visual == null) return false;
            if (op.action == Action.CREATE && !view.drawing) {
                Rect initial = initialBounds(target);
                if (!initial.isEmpty()) view.visual.set(initial);
            }
            FreeformControls controls = pending.prepared.controls;
            if (!controls.isAttached()) {
                controls.prepare(view.visual, () -> {
                    if (change == pending && !op.rollingBack()) refreshControls();
                });
                return false;
            }
            int result = present(pending.prepared, view.visual);
            if (result != ViewportWire.APPLIED) return false;
            view.active = true;
            log.accept("VIEWPORT_ATTACHED task=" + target.taskId + " visual=" + view.visual.toShortString()
                    + " op=" + op.id);
        }
        releaseControls();
        if (source != null) {
            if (oldState == State.BACKGROUND && op.docksSource()) {
                docked.put(source.taskId, pending.source);
                parkViewport(source);
                if (target != null) log.accept("FREEFORM_MINIMIZED task=" + source.taskId + " next=" + target.taskId);
            } else {
                stopViewport(source);
            }
        }
        if (target != null) {
            docked.remove(target.taskId);
            managed = pending.prepared;
        }
        change = null;
        log.accept((switch (op.action) {
            case MAXIMIZE -> "FREEFORM_MAXIMIZED task=" + source.taskId;
            case MINIMIZE -> "FREEFORM_MINIMIZED task=" + source.taskId;
            case CLOSE -> "FREEFORM_CLOSED task=" + source.taskId;
            case RESTORE -> "FREEFORM_RESTORED task=" + target.taskId;
            case CREATE -> "FREEFORM_ENTERED task=" + target.taskId;
        }) + " op=" + op.id);
        if (pending.after != null && oldState == State.BACKGROUND) main.post(pending.after);
        return true;
    }

    private void rollback(Change pending, Object oldTask, Object newTask, State oldState, State newState) {
        TaskChange op = pending.operation;
        pending.prepared.controls.hide();
        op.beginRollback(SystemClock.uptimeMillis() + CHANGE_TIMEOUT_MS);
        log.accept("FREEFORM_ROLLBACK op=" + op.id + " source=" + oldState + " target=" + newState);
        try {
            boolean restoreOld = oldState == State.BACKGROUND || oldState == State.FOREGROUND;
            if (!restoreOld && newState != State.FLOATING) return;
            Object tx = platform.newTransaction().newInstance();
            if (newState == State.FLOATING) {
                Request target = pending.target.request;
                viewportWire.send(ViewportWire.PREPARE_EXIT, target.token, null, target.viewport.client);
                setTaskMode(tx, newTask, FULLSCREEN, null, false);
            }
            if (restoreOld && canOrganize(pending.source.request.launcher)) {
                Rect bounds = restoredBounds(pending.source);
                if (!bounds.isEmpty()) setFreeform(tx, oldTask, pending.source.request, bounds, op.id);
            }
            submit(tx);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            log.accept("FREEFORM_ROLLBACK_UNCERTAIN op=" + op.id + " " + describe(failure));
        }
    }

    private void reconcile(Change pending, State oldState, State newState) {
        if (pending.target != null) {
            pending.prepared.controls.hide();
            Request target = pending.target.request;
            if (pending.operation.action == Action.RESTORE && newState == State.BACKGROUND) {
                parkViewport(target);
            } else {
                docked.remove(target.taskId);
                stopViewport(target);
            }
        }
        if (pending.source != null && oldState == State.FLOATING) {
            Viewport previous = pending.source.request.viewport;
            previous.active = previous.drawing = false;
            previous.visual = new Rect(pending.source.windowBounds);
        }
        if (pending.source != null && oldState != State.FLOATING) {
            releaseControls();
            Request source = pending.source.request;
            if (oldState == State.BACKGROUND && pending.operation.docksSource()) {
                docked.put(source.taskId, pending.source);
                parkViewport(source);
            } else {
                stopViewport(source);
            }
        }
        log.accept("FREEFORM_RECONCILED op=" + pending.operation.id + " source=" + oldState + " target=" + newState);
        change = null;
    }

    private void setFreeform(Object tx, Object task, Request request, Rect visual, long operation)
            throws ReflectiveOperationException {
        Viewport view = request.viewport;
        view.retirement++;
        view.client.generation++;
        if (viewportWire.send(ViewportWire.START, request.token, visual, view.client) != ViewportWire.APPLIED) {
            throw new IllegalStateException("Viewport activation refused");
        }
        view.visual = new Rect(visual);
        view.active = view.drawing = view.republish = false;
        view.recoverBy = 0;
        view.recoveryExitAttempted = false;
        log.accept("VIEWPORT_REQUEST task=" + request.taskId + " logical=" + request.originalBounds.toShortString()
                + " visual=" + visual.toShortString() + " op=" + operation + " generation=" + view.client.generation);
        setTaskMode(tx, task, FREEFORM, request.originalBounds, true);
    }

    private Rect visualBounds(Request request) {
        return new Rect(request.viewport.visual);
    }

    private void parkViewport(Request request) {
        retire(request, ViewportWire.PARK, ++request.viewport.retirement, 0);
    }

    private void stopViewport(Request request) {
        retire(request, ViewportWire.STOP, ++request.viewport.retirement, 0);
    }

    private void retire(Request request, int command, int ticket, int attempt) {
        Viewport view = request.viewport;
        if (ticket != view.retirement) return;
        int status = viewportWire.send(command, request.token, null, view.client);
        if (status == ViewportWire.APPLIED || status == ViewportWire.GONE) {
            view.active = view.drawing = false;
            view.visual = null;
            if (attempt > 0) log.accept("VIEWPORT_RELEASE_CONFIRMED task=" + request.taskId);
        } else if (attempt < 8) {
            main.postDelayed(() -> retire(request, command, ticket, attempt + 1), Math.min(1000, 32L << attempt));
        } else {
            log.accept("VIEWPORT_RELEASE_UNCONFIRMED task=" + request.taskId + " status=" + status);
        }
    }

    private void setTaskMode(Object transaction, Object task, int mode, Rect bounds, boolean toFront)
            throws ReflectiveOperationException {
        Object token = platform.token().get(task);
        platform.setAlwaysOnTop().invoke(transaction, token, mode == FREEFORM);
        platform.setWindowingMode().invoke(transaction, token, mode);
        platform.setBounds().invoke(transaction, token, bounds);
        platform.reorder().invoke(transaction, token, toFront);
    }

    private void submit(Object transaction) throws ReflectiveOperationException {
        platform.startTransition().invoke(platform.newOrganizer().newInstance(), TRANSIT_CHANGE, transaction);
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
            Object transaction = platform.newTransaction().newInstance();
            platform.setAlwaysOnTop().invoke(transaction, platform.token().get(task), false);
            platform.applyTransaction().invoke(platform.newOrganizer().newInstance(), transaction);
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
        return screenAllowsControls(launcher) && !(Boolean) platform.isInLockTaskMode().invoke(platform.service());
    }

    private static boolean screenAllowsControls(Context launcher) {
        KeyguardManager keyguard = launcher.getSystemService(KeyguardManager.class);
        PowerManager power = launcher.getSystemService(PowerManager.class);
        return keyguard != null && !keyguard.isKeyguardLocked() && power != null && power.isInteractive();
    }

    private boolean eligible(Object task, Context launcher) throws ReflectiveOperationException {
        if (task == null || platform.userId().getInt(task) != userId
                || platform.displayId().getInt(task) != DEFAULT_DISPLAY
                || platform.mode(task) != FULLSCREEN
                || (Integer) platform.getActivityType().invoke(task) != STANDARD_ACTIVITY
                || !platform.isRunning().getBoolean(task) || !platform.isResizeable().getBoolean(task)
                || !platform.supportsMultiWindow().getBoolean(task)) {
            return false;
        }
        ComponentName top = (ComponentName) platform.topActivity().get(task);
        return top != null && !launcher.getPackageName().equals(top.getPackageName());
    }

    private boolean canCreate(Context launcher, List<?> tasks, Object task) throws ReflectiveOperationException {
        if (!eligible(task, launcher) || isSystemPrompt((ComponentName) platform.topActivity().get(task))
                || !controlsAllowed(launcher, tasks)) {
            return false;
        }
        String candidate = ((ComponentName) platform.topActivity().get(task)).getPackageName();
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
            if (platform.displayId().getInt(task) == DEFAULT_DISPLAY && platform.isRunning().getBoolean(task)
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
        Object token = task == null ? null : platform.token().get(task);
        return token != null && request.token.equals(platform.binder(token));
    }

    private boolean isAtHomeOrOnTask(List<?> tasks, Request request) throws ReflectiveOperationException {
        for (Object task : tasks) {
            // An always-on-top floating task can precede the underlying Home or fullscreen task.
            if (managed != null && sameTask(task, managed.request)) {
                continue;
            }
            ComponentName top = (ComponentName) platform.topActivity().get(task);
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

}
