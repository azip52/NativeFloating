package io.github.azip52.nativefloating;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.error.HookFailedError;

/** Composes the owned task and its launcher controls in one SurfaceFlinger transaction. */
final class ViewportServer {
    private static final String TAG = "NativeFloating";
    private static final String LAUNCHER = "com.google.android.apps.nexuslauncher";
    private static final int FULLSCREEN = 1;
    private static final int FREEFORM = 5;
    private static final float SHADOW_RADIUS_DP = 14f;
    private static final long DRAW_TIMEOUT_MS = 350;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<IBinder, Lease> leases = new ConcurrentHashMap<>();
    private final ViewportLayout clientLayout;
    private final Class<?> taskType;
    private final Class<?> taskDisplayArea;
    private final Field atmService;
    private final Field contextField;
    private final Field lockField;
    private final Field windowManager;
    private final Field taskUser;
    private final Field windowMap;
    private final Field windowAttrs;
    private final Field transitionController;
    private final Field surfaceAnimator;
    private final Method fromBinder;
    private final Method getParent;
    private final Method getBounds;
    private final Method getDisplayContent;
    private final Method getDisplayId;
    private final Method getMode;
    private final Method getActivityType;
    private final Method getSurface;
    private final Method getSyncTransaction;
    private final Method hasSurfaceLeash;
    private final Method changes;
    private final Method changeContainer;
    private final TransitionAccess transitionAccess;
    private final Method tokenBinder;
    private final Method windowUid;
    private final Method windowVisible;
    private final Method windowTask;
    private final Method windowPosition;
    private final Method applyWithNextDraw;
    private final Constructor<?> transaction;
    private final Method isValid;
    private final Method position;
    private final Method scale;
    private final Method crop;
    private final Method cornerRadius;
    private final Method shadowRadius;
    private final Method apply;
    private final Class<?> commitListener;
    private final Method addCommitListener;
    private final Method setTaskBounds;
    private final Method setTaskMode;
    private final Method setAlwaysOnTop;
    private final Method inPlayingTransition;
    private final Method inTransition;
    private volatile int launcherUid = -1;
    private volatile Object liveWm;
    private volatile Object liveLock;

    private static final class Lease {
        final IBinder owner;
        final IBinder.DeathRecipient death;
        final Object task;
        final ViewportLayout.Snapshot snapshot;
        final Rect visual = new Rect();
        boolean repairRequested;
        final ViewportSession session = new ViewportSession();
        final TransitionGate gate = new TransitionGate();
        boolean resetAlpha;
        boolean hasTaskShadow;
        boolean shadowClearQueued;
        boolean releaseScheduled;
        Runnable releaseWhenIdle;
        boolean resetSurface;
        boolean wokeClient;
        boolean waitingForStop;
        boolean driftReported;
        final FrameOrder frames = new FrameOrder();
        Runnable drawTimeout;

        Lease(IBinder owner, IBinder.DeathRecipient death, Object task, ViewportLayout.Snapshot snapshot) {
            this.owner = owner;
            this.death = death;
            this.task = task;
            this.snapshot = snapshot;
        }

        Rect logical() {
            return snapshot.logical();
        }
    }

    private ViewportServer(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> controller = type(loader, "com.android.server.wm.WindowOrganizerController");
        Class<?> atm = type(loader, "com.android.server.wm.ActivityTaskManagerService");
        Class<?> container = type(loader, "com.android.server.wm.WindowContainer");
        Class<?> window = type(loader, "com.android.server.wm.WindowState");
        Class<?> wm = type(loader, "com.android.server.wm.WindowManagerService");
        Class<?> surface = type(loader, "android.view.SurfaceControl");
        Class<?> tx = type(loader, "android.view.SurfaceControl$Transaction");
        Class<?> transitions = type(loader, "com.android.server.wm.TransitionController");
        taskType = type(loader, "com.android.server.wm.Task");
        taskDisplayArea = type(loader, "com.android.server.wm.TaskDisplayArea");
        atmService = field(controller, "mService");
        contextField = field(atm, "mContext");
        lockField = field(atm, "mGlobalLock");
        windowManager = field(atm, "mWindowManager");
        taskUser = field(taskType, "mUserId");
        windowMap = field(wm, "mWindowMap");
        windowAttrs = field(window, "mAttrs");
        transitionController = field(container, "mTransitionController");
        surfaceAnimator = field(container, "mSurfaceAnimator");
        fromBinder = method(container, "fromBinder", IBinder.class);
        getParent = method(container, "getParent");
        getBounds = method(container, "getBounds");
        getDisplayContent = method(container, "getDisplayContent");
        getDisplayId = method(type(loader, "com.android.server.wm.DisplayContent"), "getDisplayId");
        getMode = method(container, "getWindowingMode");
        getActivityType = method(container, "getActivityType");
        getSurface = method(container, "getSurfaceControl");
        getSyncTransaction = method(container, "getSyncTransaction");
        hasSurfaceLeash = method(surfaceAnimator.getType(), "hasLeash");
        changes = method(type(loader, "android.window.TransitionInfo"), "getChanges");
        changeContainer = method(type(loader, "android.window.TransitionInfo$Change"), "getContainer");
        tokenBinder = method(type(loader, "android.window.WindowContainerToken"), "asBinder");
        windowUid = method(window, "getOwningUid");
        windowVisible = method(window, "isVisible");
        windowTask = method(window, "getTask");
        windowPosition = method(window, "transformFrameToSurfacePosition", int.class, int.class, Point.class);
        applyWithNextDraw = method(window, "applyWithNextDraw", Consumer.class);
        transaction = tx.getConstructor();
        isValid = method(surface, "isValid");
        position = method(tx, "setPosition", surface, float.class, float.class);
        scale = method(tx, "setScale", surface, float.class, float.class);
        crop = method(tx, "setWindowCrop", surface, int.class, int.class);
        cornerRadius = method(tx, "setCornerRadius", surface, float.class);
        Method shadow;
        try {
            shadow = method(tx, "setShadowRadius", surface, float.class);
        } catch (NoSuchMethodException missing) {
            shadow = null;
            Log.w(TAG, "VIEWPORT_SHADOW_UNAVAILABLE");
        }
        shadowRadius = shadow;
        apply = method(tx, "apply");
        commitListener = type(loader, "android.view.SurfaceControl$TransactionCommittedListener");
        addCommitListener = method(tx, "addTransactionCommittedListener", Executor.class, commitListener);
        setTaskBounds = method(taskType, "setBounds", Rect.class);
        setTaskMode = method(taskType, "setWindowingMode", int.class);
        setAlwaysOnTop = method(taskType, "setAlwaysOnTop", boolean.class);
        inPlayingTransition = method(transitions, "inPlayingTransition", container);
        inTransition = method(transitions, "inTransition", container);
        clientLayout = new ViewportLayout(this, loader);
        transitionAccess = TransitionAccess.resolve(loader, tx, surface);
    }

    static void install(XposedModule module, ClassLoader loader) {
        var hooks = new ArrayList<XposedInterface.HookHandle>();
        try {
            ViewportServer server = new ViewportServer(loader);
            Class<?> transition = type(loader, "com.android.server.wm.Transition");
            Class<?> tx = type(loader, "android.view.SurfaceControl$Transaction");
            Class<?> displayArray = Array.newInstance(type(loader, "com.android.server.wm.DisplayContent"), 0)
                    .getClass();
            Method finish = method(transition, "buildFinishTransaction", tx,
                    type(loader, "android.window.TransitionInfo"), displayArray);
            Method prepareSurfaces = method(server.taskType, "prepareSurfaces");
            Method onTransact = method(type(loader, "com.android.server.wm.WindowOrganizerController"),
                    "onTransact", int.class, Parcel.class, Parcel.class, int.class);
            server.clientLayout.install(module, hooks);
            server.clientLayout.watchStopped(module, hooks);
            hooks.add(module.hook(finish).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        server.buildTransitionEnd(chain.getThisObject(), chain.getArg(0), chain.getArg(1));
                        return result;
                    }));
            hooks.add(module.hook(prepareSurfaces).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        server.onTaskSurfacesPrepared(chain.getThisObject());
                        return result;
                    }));
            hooks.add(module.hook(onTransact).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if ((Integer) chain.getArg(0) != ViewportWire.TRANSACTION) {
                            return chain.proceed();
                        }
                        return server.onCommand(chain.getThisObject(), (Parcel) chain.getArg(1),
                                (Parcel) chain.getArg(2));
                    }));
            Log.i(TAG, "VIEWPORT_SERVER_READY");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError | HookFailedError unavailable) {
            for (int i = hooks.size() - 1; i >= 0; i--) {
                try {
                    hooks.get(i).unhook();
                } catch (RuntimeException | HookFailedError failure) {
                    Log.w(TAG, "VIEWPORT_UNHOOK_FAILED", failure);
                }
            }
            Log.w(TAG, "VIEWPORT_SERVER_UNAVAILABLE", unavailable);
        }
    }

    private boolean onCommand(Object controller, Parcel data, Parcel reply) {
        if (reply == null) {
            return false;
        }
        try {
            Object atm = atmService.get(controller);
            Context context = (Context) contextField.get(atm);
            int uid = Binder.getCallingUid();
            if (!authorized(context, uid)) {
                return false;
            }
            data.enforceInterface(ViewportWire.DESCRIPTOR);
            int command = data.readInt();
            IBinder token = data.readStrongBinder();
            Rect visual = data.readTypedObject(Rect.CREATOR);
            IBinder owner = data.readStrongBinder();
            long generation = data.readLong();
            ViewportWire.Chrome chrome = data.readBoolean()
                    ? new ViewportWire.Chrome(data.readStrongBinder(), data.readTypedObject(Rect.CREATOR),
                            data.readBoolean()) : null;
            if (token == null || owner == null || (chrome != null && command != ViewportWire.PRESENT)) return false;
            data.enforceNoDataAvail();
            Object lock = lockField.get(atm);
            int status;
            Rect captured = null;
            synchronized (lock) {
                liveWm = windowManager.get(atm);
                liveLock = lock;
                if (command == ViewportWire.CAPTURE) {
                    captured = capture(token, owner, lock);
                }
                status = switch (command) {
                    case ViewportWire.CAPTURE -> result(captured != null);
                    case ViewportWire.START -> result(start(token, owner, generation, visual));
                    case ViewportWire.PRESENT -> present(token, owner, generation, visual, liveWm, uid, chrome);
                    case ViewportWire.FRAME_READY -> frameReady(token, owner, generation);
                    case ViewportWire.PROBE -> probe(token, owner);
                    case ViewportWire.PREPARE_EXIT, ViewportWire.PREPARE_MAXIMIZE ->
                            prepareExit(token, owner, generation, command == ViewportWire.PREPARE_EXIT);
                    case ViewportWire.PARK -> park(token, owner, generation);
                    case ViewportWire.ENTRY_READY -> entryReady(token, owner);
                    case ViewportWire.STOP -> stop(lock, token, owner, generation);
                    default -> ViewportWire.REJECTED;
                };
            }
            reply.writeNoException();
            reply.writeInt(status);
            if (captured != null) {
                reply.writeTypedObject(captured, 0);
            }
            return true;
        } catch (ReflectiveOperationException | PackageManager.NameNotFoundException | RuntimeException
                | android.os.RemoteException failure) {
            Log.w(TAG, "VIEWPORT_COMMAND_FAILED", failure);
            reply.writeNoException();
            reply.writeInt(ViewportWire.REJECTED);
            return true;
        }
    }

    private boolean authorized(Context context, int uid) throws PackageManager.NameNotFoundException {
        if (uid == launcherUid) {
            return true;
        }
        if (context == null || context.checkCallingPermission("android.permission.MANAGE_ACTIVITY_TASKS")
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        ApplicationInfo launcher = context.getPackageManager().getApplicationInfo(LAUNCHER, 0);
        if (launcher.uid != uid
                || (launcher.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0) {
            return false;
        }
        launcherUid = uid;
        return true;
    }

    private Rect capture(IBinder token, IBinder owner, Object lock)
            throws ReflectiveOperationException, android.os.RemoteException {
        Object task = fromBinder.invoke(null, token);
        if (!taskType.isInstance(task) || !taskDisplayArea.isInstance(getParent.invoke(task))
                || taskUser.getInt(task) != 0 || (Integer) getDisplayId.invoke(getDisplayContent.invoke(task)) != 0
                || (Integer) getActivityType.invoke(task) != 1 || (Integer) getMode.invoke(task) != FULLSCREEN) {
            return null;
        }
        Lease previous = leases.get(token);
        if (previous != null) {
            return previous.owner.equals(owner) && !previous.session.releasing()
                    ? new Rect(previous.logical()) : null;
        }
        if (leases.size() >= 3) {
            return null;
        }
        ViewportLayout.Snapshot snapshot = clientLayout.capture(task, (Rect) getBounds.invoke(task));
        if (snapshot == null || snapshot.logical().isEmpty()) {
            return null;
        }
        IBinder.DeathRecipient death = () -> main.post(() -> releaseOwner(lock, token, owner));
        owner.linkToDeath(death, 0);
        leases.put(token, new Lease(owner, death, task, snapshot));
        return new Rect(snapshot.logical());
    }

    private int probe(IBinder token, IBinder owner) throws ReflectiveOperationException {
        Lease lease = leases.get(token);
        if (lease == null || !lease.owner.equals(owner) || fromBinder.invoke(null, token) != lease.task
                || getParent.invoke(lease.task) == null) {
            return ViewportWire.GONE;
        }
        return ViewportWire.APPLIED;
    }

    private boolean start(IBinder token, IBinder owner, long generation, Rect visual) throws ReflectiveOperationException {
        Lease lease = leases.get(token);
        if (lease == null || !lease.owner.equals(owner) || (Integer) getMode.invoke(lease.task) != FULLSCREEN
                || !sameAspect(lease.logical(), visual) || !lease.session.start(generation)) {
            return false;
        }
        lease.repairRequested = false;
        cancelDraw(lease);
        lease.waitingForStop = false;
        lease.driftReported = false;
        lease.wokeClient = false;
        lease.gate.arm(TransitionGate.TO_FRONT, SystemClock.uptimeMillis());
        lease.visual.set(visual);
        return true;
    }

    private int prepareExit(IBinder token, IBinder owner, long generation, boolean hide) throws ReflectiveOperationException {
        Lease lease = leases.get(token);
        if (lease == null || !lease.owner.equals(owner) || !lease.session.accepts(generation)
                || !ownsFreeformTask(lease)) return ViewportWire.REJECTED;
        cancelDraw(lease);
        if (hide) lease.gate.arm(TransitionGate.TO_BACK, SystemClock.uptimeMillis());
        return ViewportWire.APPLIED;
    }

    private int entryReady(IBinder token, IBinder owner) throws ReflectiveOperationException {
        Lease lease = leases.get(token);
        if (lease == null || !lease.owner.equals(owner) || (Integer) getMode.invoke(lease.task) != FULLSCREEN) {
            return ViewportWire.REJECTED;
        }
        if (lease.session.generation() != 0 || lease.session.releasing()) return ViewportWire.REJECTED;
        lease.waitingForStop = playingTransition(lease.task) || !clientLayout.hasStopped(lease.task);
        return lease.waitingForStop ? ViewportWire.BUSY : ViewportWire.APPLIED;
    }

    void onActivityStopped(Object task) {
        for (Lease lease : leases.values()) {
            if (lease.task == task && lease.waitingForStop) {
                wakeEntry(lease);
                return;
            }
        }
    }

    private void wakeEntry(Lease lease) {
        lease.waitingForStop = false;
        main.post(() -> ViewportWire.notifyReady(lease.owner, 0));
    }

    private int frameReady(IBinder token, IBinder owner, long generation) throws ReflectiveOperationException {
        Lease lease = leases.get(token);
        if (lease == null || !lease.owner.equals(owner) || !lease.session.accepts(generation)) {
            return ViewportWire.REJECTED;
        }
        if (lease.frames.pending()) return ViewportWire.BUSY;
        return lease.session.presented() && usable(lease) ? ViewportWire.APPLIED : ViewportWire.REJECTED;
    }

    private boolean playingTransition(Object task) throws ReflectiveOperationException {
        return (Boolean) inPlayingTransition.invoke(transitionController.get(task), task);
    }

    private int present(IBinder token, IBinder owner, long generation, Rect visual, Object wm, int uid,
            ViewportWire.Chrome chrome) throws ReflectiveOperationException {
        Lease lease = leases.get(token);
        if (lease == null || !lease.owner.equals(owner) || !lease.session.accepts(generation)
                || (Integer) getMode.invoke(lease.task) != FREEFORM || !validPose(lease.task, lease.logical(), visual)) {
            return ViewportWire.REJECTED;
        }
        // A newer relayout would supersede WM's outstanding sync sequence and drop its buffer.
        // Keep only the latest pointer sample on the launcher until the current draw is merged.
        if (lease.frames.pending() || playingTransition(lease.task) || hasLeash(lease.task)) {
            return ViewportWire.BUSY;
        }
        if (!usable(lease)) {
            if (!ownsFreeformTask(lease)) {
                return ViewportWire.REJECTED;
            }
            // Shell can resize the native task independently of our corner controls.
            // Let its transition finish before restoring the captured logical size.
            if (!lease.repairRequested && !nativeOwnsSurface(lease.task)) {
                Rect current = (Rect) getBounds.invoke(lease.task);
                Rect restored = new Rect(lease.logical());
                restored.offsetTo(current.left, current.top);
                setTaskBounds.invoke(lease.task, restored);
                lease.repairRequested = true;
            }
            return ViewportWire.BUSY;
        }
        Object taskSurface = getSurface.invoke(lease.task);
        if (!validSurface(taskSurface)) {
            return ViewportWire.BUSY;
        }
        Object window = chrome == null ? null : controlWindow(wm, uid, chrome);
        if (chrome != null && window == null) return ViewportWire.BUSY;
        if (chrome != null && chrome.redraw()) {
            // Relayout may expose the new buffer a frame before WM finishes drawing it.
            // Keep the validated control container behind the same gate as the incoming task.
            Object controls = !lease.session.presented() && lease.resetAlpha ? getSurface.invoke(window) : null;
            if (controls != null) {
                Object mask = transaction.newInstance();
                try {
                    transitionAccess.alpha.invoke(mask, controls, 0f);
                    apply.invoke(mask);
                } finally {
                    closeTransaction(mask);
                }
            }
            long sequence = lease.frames.request();
            Consumer<Object> draw = tx -> finishDraw(lease, generation, sequence, visual, controls, tx);
            try {
                applyWithNextDraw.invoke(window, draw);
                watchDraw(lease, generation, sequence);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                cancelDraw(lease);
                throw failure;
            }
            return ViewportWire.DRAW_PENDING;
        }
        Object tx = transaction.newInstance();
        try {
            if (window != null) {
                Point parent = new Point();
                windowPosition.invoke(window, chrome.frame().left, chrome.frame().top, parent);
                position.invoke(tx, getSurface.invoke(window), (float) parent.x, (float) parent.y);
            }
            cancelDraw(lease);
            compose(tx, taskSurface, lease, visual);
            apply.invoke(tx);
            markPresented(lease, generation, visual);
            return ViewportWire.APPLIED;
        } finally {
            closeTransaction(tx);
        }
    }

    private void compose(Object tx, Object surface, Lease lease, Rect visual) throws ReflectiveOperationException {
        setPresentation(tx, surface, lease, visual);
        if (lease.resetAlpha) transitionAccess.alpha.invoke(tx, surface, 1f);
    }

    private void markPresented(Lease lease, long generation, Rect visual) {
        lease.resetAlpha = false;
        lease.visual.set(visual);
        lease.session.presented(generation);
        lease.repairRequested = lease.driftReported = false;
    }

    // Called by WindowState under the WM lock, in the transaction containing the new control buffer.
    private void finishDraw(Lease lease, long generation, long sequence, Rect visual, Object controls, Object tx) {
        if (!lease.session.accepts(generation) || !lease.frames.complete(sequence)) return;
        try {
            Object surface = getSurface.invoke(lease.task);
            if (!usable(lease) || !validPose(lease.task, lease.logical(), visual)
                    || !validSurface(surface) || nativeOwnsSurface(lease.task)) {
                notifyClient(lease);
                return;
            }
            boolean first = !lease.session.presented();
            if (controls != null) {
                if (!validSurface(controls)) {
                    notifyClient(lease);
                    return;
                }
                transitionAccess.alpha.invoke(tx, controls, 1f);
            }
            compose(tx, surface, lease, visual);
            markPresented(lease, generation, visual);
            if (first) {
                Log.i(TAG, "VIEWPORT_DRAW_MERGED generation=" + generation);
                notifyClient(lease);
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w(TAG, "VIEWPORT_DRAW_FAILED", failure);
            notifyClient(lease);
        } finally {
            if (!lease.frames.pending()) clearTimeout(lease);
        }
    }

    private void watchDraw(Lease lease, long generation, long sequence) {
        clearTimeout(lease);
        lease.drawTimeout = () -> {
            synchronized (liveLock) {
                if (!lease.session.accepts(generation) || !lease.frames.complete(sequence)) return;
                lease.drawTimeout = null;
                Log.w(TAG, "VIEWPORT_DRAW_TIMEOUT generation=" + generation);
                // The client rechecks ownership, visibility and the last requested pose.
                notifyClient(lease);
            }
        };
        main.postDelayed(lease.drawTimeout, DRAW_TIMEOUT_MS);
    }

    private void clearTimeout(Lease lease) {
        if (lease.drawTimeout != null) main.removeCallbacks(lease.drawTimeout);
        lease.drawTimeout = null;
    }

    private void cancelDraw(Lease lease) {
        clearTimeout(lease);
        lease.frames.invalidate();
    }

    private Object controlWindow(Object wm, int uid, ViewportWire.Chrome item) throws ReflectiveOperationException {
        if (item.window() == null || item.frame() == null || item.frame().isEmpty()) return null;
        Object window = ((Map<?, ?>) windowMap.get(wm)).get(item.window());
        if (window == null || (Integer) windowUid.invoke(window) != uid
                || !(Boolean) windowVisible.invoke(window)) return null;
        var attrs = (WindowManager.LayoutParams) windowAttrs.get(window);
        return attrs.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                && FreeformControls.WINDOW_TITLE.contentEquals(attrs.getTitle())
                && validSurface(getSurface.invoke(window)) ? window : null;
    }

    private boolean validPose(Object task, Rect logical, Rect visual) throws ReflectiveOperationException {
        Object parent = getParent.invoke(task);
        return parent != null && sameAspect(logical, visual) && ((Rect) getBounds.invoke(parent)).contains(visual);
    }

    private boolean sameAspect(Rect logical, Rect visual) {
        return visual != null && !visual.isEmpty() && !logical.isEmpty()
                && visual.width() <= logical.width() && visual.height() <= logical.height()
                && Math.abs(visual.height() - (double) visual.width() * logical.height() / logical.width()) <= 2;
    }

    private boolean ownsFreeformTask(Lease lease) throws ReflectiveOperationException {
        return taskDisplayArea.isInstance(getParent.invoke(lease.task))
                && taskUser.getInt(lease.task) == 0
                && (Integer) getDisplayId.invoke(getDisplayContent.invoke(lease.task)) == 0
                && (Integer) getMode.invoke(lease.task) == FREEFORM;
    }

    private boolean usable(Lease lease) throws ReflectiveOperationException {
        if (!ownsFreeformTask(lease)) {
            return false;
        }
        Rect current = (Rect) getBounds.invoke(lease.task);
        return current.width() == lease.logical().width() && current.height() == lease.logical().height();
    }

    private boolean validSurface(Object surface) throws ReflectiveOperationException {
        return surface != null && (Boolean) isValid.invoke(surface);
    }

    private void setPresentation(Object tx, Object surface, Lease lease, Rect visual)
            throws ReflectiveOperationException {
        Rect logical = lease.logical();
        Rect parent = (Rect) getBounds.invoke(getParent.invoke(lease.task));
        float factor = (float) visual.width() / logical.width();
        position.invoke(tx, surface, (float) (visual.left - parent.left), (float) (visual.top - parent.top));
        scale.invoke(tx, surface, factor, factor);
        crop.invoke(tx, surface, logical.width(), logical.height());
        float density = lease.snapshot.configuration().densityDpi / 160f;
        float radius = FreeformControls.CORNER_RADIUS_DP * density / factor;
        cornerRadius.invoke(tx, surface, Math.min(radius, Math.min(logical.width(), logical.height()) / 2f));
        // SurfaceFlinger casts this from the post-transform crop, including while Shell animates the task.
        if (shadowRadius != null) {
            shadowRadius.invoke(tx, surface, SHADOW_RADIUS_DP * density);
            lease.hasTaskShadow = true;
            lease.shadowClearQueued = false;
        }
    }

    /** Optional bindings: a changed Shell contract must not disable steady-state composition. */
    private record TransitionAccess(Field start, Method mode, Method alpha) {
        static TransitionAccess resolve(ClassLoader loader, Class<?> tx, Class<?> surface) {
            try {
                return new TransitionAccess(field(type(loader, "com.android.server.wm.Transition"), "mStartTransaction"),
                        method(type(loader, "android.window.TransitionInfo$Change"), "getMode"),
                        method(tx, "setAlpha", surface, float.class));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                Log.w(TAG, "VIEWPORT_GATE_UNAVAILABLE", unavailable);
                return null;
            }
        }
    }

    private void protectTransition(Object transition, Object finish, List<?> participants) {
        if (transitionAccess == null) return;
        try {
            Object start = transitionAccess.start.get(transition);
            if (start == null || start == finish) return;
            for (Object participant : participants) {
                Object token = changeContainer.invoke(participant);
                if (token == null) continue;
                IBinder key = (IBinder) tokenBinder.invoke(token);
                Lease lease = leases.get(key);
                if (lease == null || fromBinder.invoke(null, key) != lease.task) continue;
                int mode = (Integer) transitionAccess.mode.invoke(participant);
                if (!lease.gate.take(mode, SystemClock.uptimeMillis())) continue;
                if (mode == TransitionGate.TO_FRONT && !canPresent(lease)) continue;
                if (mode == TransitionGate.TO_BACK && (Integer) getMode.invoke(lease.task) != FULLSCREEN) continue;
                Object surface = getSurface.invoke(lease.task);
                if (!validSurface(surface)) continue;
                // Shell may reset matrix, crop and parent at START. Hide only this task while
                // those intermediate transforms apply. On entry the first control buffer reveals
                // the task. Exit always restores alpha before the task is parked.
                transitionAccess.alpha.invoke(finish, surface, mode == TransitionGate.TO_FRONT ? 0f : 1f);
                lease.resetAlpha = true;
                transitionAccess.alpha.invoke(start, surface, 0f);
                Log.i(TAG, "VIEWPORT_GATE mode=" + mode + " generation=" + lease.session.generation());
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w(TAG, "VIEWPORT_GATE_FAILED", failure);
        }
    }

    private void buildTransitionEnd(Object transition, Object tx, Object info) {
        if (leases.isEmpty()) {
            return;
        }
        // The shell finish transaction restores native geometry, including the unit matrix.
        // Write our geometry after that reset, alongside the native reparent and cleanup.
        try {
            List<?> participants = (List<?>) changes.invoke(info);
            protectTransition(transition, tx, participants);
            for (Lease lease : leases.values()) {
                if (!canPresent(lease) || !ownsTransitionParticipant(lease.task, participants)) {
                    continue;
                }
                Object surface = getSurface.invoke(lease.task);
                if (validSurface(surface)) {
                    setPresentation(tx, surface, lease, lease.visual);
                    wakeAfterCommit(tx, lease);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w(TAG, "VIEWPORT_TRANSITION_FAILED", failure);
        }
    }

    private boolean ownsTransitionParticipant(Object task, List<?> participants)
            throws ReflectiveOperationException {
        for (Object change : participants) {
            Object token = changeContainer.invoke(change);
            if (token == null) {
                continue;
            }
            Object container = fromBinder.invoke(null, tokenBinder.invoke(token));
            if (containsContainer(task, container) || containsContainer(container, task)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsContainer(Object parent, Object child) throws ReflectiveOperationException {
        for (Object current = child; current != null; current = getParent.invoke(current)) {
            if (parent == current) {
                return true;
            }
        }
        return false;
    }

    private boolean canPresent(Lease lease) throws ReflectiveOperationException {
        return lease.session.active() && usable(lease) && validPose(lease.task, lease.logical(), lease.visual);
    }

    private boolean hasLeash(Object task) throws ReflectiveOperationException {
        return (Boolean) hasSurfaceLeash.invoke(surfaceAnimator.get(task));
    }

    private boolean nativeOwnsSurface(Object task) throws ReflectiveOperationException {
        return hasLeash(task) || (Boolean) inTransition.invoke(transitionController.get(task), task);
    }

    private void onTaskSurfacesPrepared(Object task) {
        try {
            for (Lease lease : leases.values()) {
                if (lease.task != task) {
                    continue;
                }
                if (lease.session.releasing()) {
                    if (lease.releaseWhenIdle != null && !nativeOwnsSurface(task)) {
                        main.post(lease.releaseWhenIdle);
                        lease.releaseWhenIdle = null;
                    }
                    return;
                }
                if (lease.waitingForStop && !playingTransition(task) && clientLayout.hasStopped(task)) {
                    wakeEntry(lease);
                }
                if (lease.session.presented() && !lease.driftReported && !usable(lease)) {
                    lease.driftReported = true;
                    notifyClient(lease);
                }
                if (lease.hasTaskShadow && !lease.shadowClearQueued && (Integer) getMode.invoke(task) != FREEFORM) {
                    clearTaskShadow(lease, getSyncTransaction.invoke(task));
                    lease.shadowClearQueued = true;
                } else if (!lease.frames.pending() && canPresent(lease) && !nativeOwnsSurface(task)) {
                    Object surface = getSurface.invoke(task);
                    if (validSurface(surface)) {
                        // Follow window relayout and other native updates in the same transaction.
                        setPresentation(getSyncTransaction.invoke(task), surface, lease, lease.visual);
                        wakeClient(lease);
                    }
                }
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w(TAG, "VIEWPORT_PREPARE_SURFACE_FAILED", failure);
        }
    }

    private void wakeAfterCommit(Object tx, Lease lease) throws ReflectiveOperationException {
        long generation = lease.session.generation();
        Executor executor = command -> main.post(command);
        Object listener = Proxy.newProxyInstance(commitListener.getClassLoader(), new Class<?>[]{commitListener},
                (proxy, method, args) -> switch (method.getName()) {
                    case "onTransactionCommitted" -> {
                        synchronized (liveLock) {
                            if (lease.session.accepts(generation)) wakeClient(lease);
                        }
                        yield null;
                    }
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "NativeFloating transition commit listener";
                    default -> null;
                });
        addCommitListener.invoke(tx, executor, listener);
    }

    private void wakeClient(Lease lease) {
        if (lease.session.presented() || lease.wokeClient) return;
        lease.wokeClient = true;
        notifyClient(lease);
    }

    private void notifyClient(Lease lease) {
        long generation = lease.session.generation();
        main.post(() -> ViewportWire.notifyReady(lease.owner, generation));
    }

    boolean hasActiveLayouts() {
        return !leases.isEmpty();
    }

    ViewportLayout.Active layoutForTask(Object task) throws ReflectiveOperationException {
        Object lock = liveLock;
        if (task == null || lock == null || leases.isEmpty()) {
            return null;
        }
        synchronized (lock) {
            return layoutForTaskLocked(task);
        }
    }

    private ViewportLayout.Active layoutForTaskLocked(Object task) throws ReflectiveOperationException {
        for (Lease lease : leases.values()) {
            if (lease.task == task && lease.session.active() && !lease.visual.isEmpty()
                    && (Integer) getMode.invoke(task) == FREEFORM) {
                return new ViewportLayout.Active(lease.snapshot, new Rect((Rect) getBounds.invoke(task)),
                        new Rect(lease.visual));
            }
        }
        return null;
    }

    ViewportLayout.Active layoutForWindow(Object client) throws ReflectiveOperationException {
        Object lock = liveLock;
        if (!(client instanceof IInterface window) || lock == null || leases.isEmpty()) {
            return null;
        }
        synchronized (lock) {
            Object state = ((Map<?, ?>) windowMap.get(liveWm)).get(window.asBinder());
            return state == null ? null : layoutForTaskLocked(windowTask.invoke(state));
        }
    }

    private void clearTaskShadow(Lease lease, Object tx) throws ReflectiveOperationException {
        Object surface = getSurface.invoke(lease.task);
        if (shadowRadius != null && validSurface(surface)) {
            shadowRadius.invoke(tx, surface, 0f);
        }
    }

    private int park(IBinder token, IBinder owner, long generation) throws ReflectiveOperationException {
        Lease lease = leases.get(token);
        if (lease == null || !lease.owner.equals(owner)) return ViewportWire.GONE;
        if ((Integer) getMode.invoke(lease.task) != FULLSCREEN) return ViewportWire.BUSY;
        if (!lease.session.park(generation)) return ViewportWire.REJECTED;
        cancelDraw(lease);
        lease.visual.setEmpty();
        // prepareSurfaces clears the shadow in the native exit transaction.
        return ViewportWire.APPLIED;
    }

    private int stop(Object lock, IBinder token, IBinder owner, long generation) {
        Lease lease = leases.get(token);
        if (lease == null || !lease.owner.equals(owner)) return ViewportWire.GONE;
        if (!lease.session.release(generation)) return ViewportWire.REJECTED;
        cancelDraw(lease);
        lease.waitingForStop = false;
        return finishRelease(lock, token, lease, 0);
    }

    private void releaseOwner(Object lock, IBinder token, IBinder owner) {
        synchronized (lock) {
            Lease lease = leases.get(token);
            if (lease != null && lease.owner.equals(owner)) {
                stop(lock, token, owner, lease.session.generation());
            }
        }
    }

    // Called with the WM lock. Do not drop ownership until rollback has actually succeeded.
    private int finishRelease(Object lock, IBinder token, Lease lease, int attempt) {
        if (leases.get(token) != lease) return ViewportWire.GONE;
        if (lease.releaseScheduled) return ViewportWire.BUSY;
        try {
            if (restoreTask(token, lease)) {
                leases.remove(token, lease);
                if (lease.owner.isBinderAlive()) {
                    try {
                        lease.owner.unlinkToDeath(lease.death, 0);
                    } catch (RuntimeException ignored) {
                        // The owner can die between isBinderAlive and unlink.
                    }
                }
                return ViewportWire.APPLIED;
            }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            if (attempt == 0) Log.w(TAG, "VIEWPORT_RELEASE_RETRY", failure);
        }
        if (attempt >= 24) {
            if (attempt == 24) {
                lease.releaseWhenIdle = () -> {
                    synchronized (lock) {
                        finishRelease(lock, token, lease, 25);
                    }
                };
            }
            Log.w(TAG, "VIEWPORT_RELEASE_PENDING generation=" + lease.session.generation());
            return ViewportWire.BUSY;
        }
        lease.releaseScheduled = true;
        main.postDelayed(() -> {
            synchronized (lock) {
                lease.releaseScheduled = false;
                finishRelease(lock, token, lease, attempt + 1);
            }
        }, Math.min(200, 16L << Math.min(4, attempt)));
        return ViewportWire.BUSY;
    }

    private boolean restoreTask(IBinder token, Lease lease) throws ReflectiveOperationException {
        Object task = lease.task;
        if (fromBinder.invoke(null, token) != task || !taskDisplayArea.isInstance(getParent.invoke(task))
                || taskUser.getInt(task) != 0 || (Integer) getDisplayId.invoke(getDisplayContent.invoke(task)) != 0) {
            return true;
        }
        if (!lease.session.restoreOnRelease() && !lease.hasTaskShadow && !lease.resetAlpha) return true;
        int mode = (Integer) getMode.invoke(task);
        if (mode != FREEFORM && mode != FULLSCREEN) return true;
        if (mode == FREEFORM && !lease.session.restoreOnRelease()) return true;
        if (nativeOwnsSurface(task)) return false;
        if (mode == FREEFORM) {
            // Only an active, still-owned freeform needs emergency normalization.
            lease.resetSurface = true;
            setAlwaysOnTop.invoke(task, false);
            setTaskBounds.invoke(task, new Object[]{null});
            setTaskMode.invoke(task, FULLSCREEN);
            if ((Integer) getMode.invoke(task) != FULLSCREEN || nativeOwnsSurface(task)) return false;
        }
        if (!lease.resetSurface && !lease.hasTaskShadow && !lease.resetAlpha) return true;
        Object surface = getSurface.invoke(task);
        if (!validSurface(surface)) return true;
        Object tx = transaction.newInstance();
        try {
            if (lease.hasTaskShadow) clearTaskShadow(lease, tx);
            if (lease.resetAlpha) transitionAccess.alpha.invoke(tx, surface, 1f);
            if (lease.resetSurface) {
                position.invoke(tx, surface, 0f, 0f);
                scale.invoke(tx, surface, 1f, 1f);
                crop.invoke(tx, surface, -1, -1);
                cornerRadius.invoke(tx, surface, 0f);
            }
            apply.invoke(tx);
            lease.hasTaskShadow = false;
            return true;
        } finally {
            closeTransaction(tx);
        }
    }

    private static void closeTransaction(Object tx) {
        try {
            ((AutoCloseable) tx).close();
        } catch (Exception ignored) {
            // An unavailable close must not escape to an Android window-management caller.
        }
    }

    private static Class<?> type(ClassLoader loader, String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field result = type.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    static Method method(Class<?> type, String name, Class<?>... parameters) throws NoSuchMethodException {
        for (Class<?> owner = type; owner != null; owner = owner.getSuperclass()) {
            try {
                Method result = owner.getDeclaredMethod(name, parameters);
                result.setAccessible(true);
                return result;
            } catch (NoSuchMethodException inherited) {
                // Continue through the WindowContainer hierarchy.
            }
        }
        throw new NoSuchMethodException(type.getName() + "." + name);
    }

    private static int result(boolean success) {
        return success ? ViewportWire.APPLIED : ViewportWire.REJECTED;
    }
}
