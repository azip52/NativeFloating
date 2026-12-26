package io.github.azip52.nativefloating;

import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;
import android.view.WindowInsets;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/** Sends the captured fullscreen layout to clients of the owned freeform task. */
final class ViewportLayout {
    private static final String TAG = "NativeFloating";
    private final ViewportServer server;
    private final ClassLoader loader;
    private final Class<?> insetsState;
    private final Class<?> merged;
    private final Class<?> clientWindow;
    private final Class<?> activity;
    private final Field windowConfig;
    private final Method contentBounds;
    private final Method appBounds;
    private final Method maxBounds;
    private final Method rotation;
    private final Method displayRotation;
    private final Method setBounds;
    private final Method setAppBounds;
    private final Method setMaxBounds;
    private final Method setRotation;
    private final Method setDisplayRotation;
    private final Method setMode;
    private final Method topActivity;
    private final Method mainWindow;
    private final Method activityByToken;
    private final Method activityTask;
    private final Method activityConfig;
    private final Method activityState;
    private final Method windowInsets;
    private final Constructor<?> copyInsets;
    private final Method setInsets;
    private final Method displayFrame;
    private final Method setDisplayFrame;
    private final Method sourceCount;
    private final Method sourceAt;
    private final Method sourceType;
    private final Method sourceId;
    private final Method frame;
    private final Method visibleFrame;
    private final Method setFrame;
    private final Method setVisibleFrame;
    private final Method removeSource;
    private final Method addSource;
    private final Constructor<?> copySource;
    private final Constructor<?> newMerged;
    private final Method globalConfig;
    private final Method mergedConfig;
    private final Method updateMerged;

    record Snapshot(Configuration configuration, Rect original, Rect app, Rect maximum,
            Rect logical, int rotation, int displayRotation, Object insets) {}

    record Active(Snapshot snapshot, Rect taskBounds, Rect visualBounds) {}

    ViewportLayout(ViewportServer server, ClassLoader loader) throws ReflectiveOperationException {
        this.server = server;
        this.loader = loader;
        activity = type("com.android.server.wm.ActivityRecord");
        Class<?> window = type("com.android.server.wm.WindowState");
        Class<?> task = type("com.android.server.wm.Task");
        clientWindow = type("android.view.IWindow");
        insetsState = type("android.view.InsetsState");
        Class<?> source = type("android.view.InsetsSource");
        merged = type("android.util.MergedConfiguration");
        Class<?> config = type("android.app.WindowConfiguration");
        windowConfig = ViewportServer.field(Configuration.class, "windowConfiguration");
        contentBounds = ViewportServer.method(config, "getBounds");
        appBounds = ViewportServer.method(config, "getAppBounds");
        maxBounds = ViewportServer.method(config, "getMaxBounds");
        rotation = ViewportServer.method(config, "getRotation");
        displayRotation = ViewportServer.method(config, "getDisplayRotation");
        setBounds = ViewportServer.method(config, "setBounds", Rect.class);
        setAppBounds = ViewportServer.method(config, "setAppBounds", Rect.class);
        setMaxBounds = ViewportServer.method(config, "setMaxBounds", Rect.class);
        setRotation = ViewportServer.method(config, "setRotation", int.class);
        setDisplayRotation = ViewportServer.method(config, "setDisplayRotation", int.class);
        setMode = ViewportServer.method(config, "setWindowingMode", int.class);
        topActivity = ViewportServer.method(task, "topRunningActivityLocked");
        mainWindow = ViewportServer.method(activity, "findMainWindow");
        activityByToken = ViewportServer.method(activity, "forTokenLocked", IBinder.class);
        activityTask = ViewportServer.method(activity, "getTask");
        activityConfig = ViewportServer.method(activity, "getConfiguration");
        activityState = ViewportServer.method(activity, "getState");
        windowInsets = ViewportServer.method(window, "getInsetsState");
        copyInsets = insetsState.getConstructor(insetsState, boolean.class);
        setInsets = ViewportServer.method(insetsState, "set", insetsState, boolean.class);
        displayFrame = ViewportServer.method(insetsState, "getDisplayFrame");
        setDisplayFrame = ViewportServer.method(insetsState, "setDisplayFrame", Rect.class);
        sourceCount = ViewportServer.method(insetsState, "sourceSize");
        sourceAt = ViewportServer.method(insetsState, "sourceAt", int.class);
        sourceType = ViewportServer.method(source, "getType");
        sourceId = ViewportServer.method(source, "getId");
        frame = ViewportServer.method(source, "getFrame");
        visibleFrame = ViewportServer.method(source, "getVisibleFrame");
        setFrame = ViewportServer.method(source, "setFrame", Rect.class);
        setVisibleFrame = ViewportServer.method(source, "setVisibleFrame", Rect.class);
        removeSource = ViewportServer.method(insetsState, "removeSource", int.class);
        addSource = ViewportServer.method(insetsState, "addSource", source);
        copySource = source.getConstructor(source);
        newMerged = merged.getConstructor(Configuration.class, Configuration.class);
        globalConfig = ViewportServer.method(merged, "getGlobalConfiguration");
        mergedConfig = ViewportServer.method(merged, "getMergedConfiguration");
        updateMerged = ViewportServer.method(merged, "setTo", merged);
    }

    Snapshot capture(Object task, Rect fallback) throws ReflectiveOperationException {
        Object top = topActivity.invoke(task);
        if (top == null) {
            return null;
        }
        var configuration = new Configuration((Configuration) activityConfig.invoke(top));
        Object window = windowConfig.get(configuration);
        Rect original = copy((Rect) contentBounds.invoke(window));
        if (original == null || original.isEmpty()) {
            original = new Rect(fallback);
        }
        Rect logical = new Rect(0, 0, original.width(), original.height());
        Object main = mainWindow.invoke(top);
        Object insets = main == null ? null : copyInsets.newInstance(windowInsets.invoke(main), true);
        return new Snapshot(configuration, original, copy((Rect) appBounds.invoke(window)),
                copy((Rect) maxBounds.invoke(window)), logical, (Integer) rotation.invoke(window),
                (Integer) displayRotation.invoke(window), insets);
    }

    boolean hasStopped(Object task) throws ReflectiveOperationException {
        Object top = topActivity.invoke(task);
        return top != null && activityState.invoke(top) instanceof Enum<?> state
                && state.name().equals("STOPPED");
    }

    private Configuration configuration(Configuration outgoing, Active active) throws ReflectiveOperationException {
        Snapshot snapshot = active.snapshot;
        Configuration fixed = new Configuration(outgoing);
        Configuration original = snapshot.configuration;
        fixed.orientation = original.orientation;
        fixed.densityDpi = original.densityDpi;
        fixed.screenWidthDp = original.screenWidthDp;
        fixed.screenHeightDp = original.screenHeightDp;
        fixed.smallestScreenWidthDp = original.smallestScreenWidthDp;
        fixed.screenLayout = original.screenLayout;
        Object window = windowConfig.get(fixed);
        setMode.invoke(window, 1);
        Rect viewport = new Rect(snapshot.logical);
        viewport.offsetTo(active.taskBounds.left, active.taskBounds.top);
        setBounds.invoke(window, viewport);
        int dx = active.taskBounds.left - snapshot.original.left;
        int dy = active.taskBounds.top - snapshot.original.top;
        setAppBounds.invoke(window, translated(snapshot.app, dx, dy));
        setMaxBounds.invoke(window, snapshot.maximum == null || snapshot.maximum.isEmpty()
                ? viewport : translated(snapshot.maximum, dx, dy));
        setRotation.invoke(window, snapshot.rotation);
        setDisplayRotation.invoke(window, snapshot.displayRotation);
        return fixed;
    }

    private Object merged(Object outgoing, Active active) throws ReflectiveOperationException {
        Configuration full = configuration((Configuration) mergedConfig.invoke(outgoing), active);
        return newMerged.newInstance((Configuration) globalConfig.invoke(outgoing), full);
    }

    private Object insets(Object outgoing, Active active) throws ReflectiveOperationException {
        Snapshot snapshot = active.snapshot;
        if (snapshot.insets == null) {
            return outgoing;
        }
        Object result = copyInsets.newInstance(snapshot.insets, true);
        int dx = active.taskBounds.left - snapshot.original.left;
        int dy = active.taskBounds.top - snapshot.original.top;
        setDisplayFrame.invoke(result, translated((Rect) displayFrame.invoke(result), dx, dy));
        for (int i = (Integer) sourceCount.invoke(result) - 1; i >= 0; i--) {
            Object source = sourceAt.invoke(result, i);
            if ((Integer) sourceType.invoke(source) == WindowInsets.Type.ime()) {
                removeSource.invoke(result, sourceId.invoke(source));
            } else {
                setFrame.invoke(source, translated((Rect) frame.invoke(source), dx, dy));
                setVisibleFrame.invoke(source, translated((Rect) visibleFrame.invoke(source), dx, dy));
            }
        }
        for (int i = 0; i < (Integer) sourceCount.invoke(outgoing); i++) {
            Object source = sourceAt.invoke(outgoing, i);
            if ((Integer) sourceType.invoke(source) == WindowInsets.Type.ime()) {
                Object keyboard = copySource.newInstance(source);
                setFrame.invoke(keyboard, mapPhysical((Rect) frame.invoke(keyboard), active));
                setVisibleFrame.invoke(keyboard, mapPhysical((Rect) visibleFrame.invoke(keyboard), active));
                addSource.invoke(result, keyboard);
            }
        }
        return result;
    }

    private static Rect mapPhysical(Rect source, Active active) {
        if (source == null || source.isEmpty()) {
            return copy(source);
        }
        Rect visual = active.visualBounds;
        Rect logical = active.taskBounds;
        float inverseScale = (float) active.snapshot.logical.width() / visual.width();
        return new Rect(logical.left + Math.round((source.left - visual.left) * inverseScale),
                logical.top + Math.round((source.top - visual.top) * inverseScale),
                logical.left + Math.round((source.right - visual.left) * inverseScale),
                logical.top + Math.round((source.bottom - visual.top) * inverseScale));
    }

    void install(XposedModule module, List<XposedInterface.HookHandle> hooks) throws ReflectiveOperationException {
        for (String name : List.of("LaunchActivityItem", "ActivityRelaunchItem", "ActivityConfigurationChangeItem",
                "MoveToDisplayItem", "WindowStateResizeItem")) {
            Class<?> type = type("android.app.servertransaction." + name);
            Class<?> tokenType = "WindowStateResizeItem".equals(name) ? clientWindow : IBinder.class;
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                Class<?>[] parameters = constructor.getParameterTypes();
                if (parameters.length == 0 || parameters[0] != tokenType) {
                    continue;
                }
                hooks.add(module.hook(constructor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object[] args = null;
                            try {
                                Object token = chain.getArg(0);
                                Active active = tokenType == clientWindow ? server.layoutForWindow(token)
                                        : forActivity(token);
                                if (active != null) {
                                    args = mapArguments(parameters, chain, active);
                                }
                            } catch (ReflectiveOperationException | RuntimeException failure) {
                                Log.w(TAG, "VIEWPORT_CLIENT_CONFIGURATION_FAILED", failure);
                            }
                            return args == null ? chain.proceed() : chain.proceed(args);
                        }));
            }
        }
        installProcessHook(module, hooks);
        installWindowReplies(module, hooks);
        Method notifyInsets = ViewportServer.method(type("android.view.IWindow$Stub$Proxy"),
                "insetsControlChanged", insetsState, type("android.view.InsetsSourceControl$Array"));
        hooks.add(module.hook(notifyInsets).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object[] args = null;
                    try {
                        Active active = server.layoutForWindow(chain.getThisObject());
                        if (active != null && chain.getArg(0) != null) {
                            args = new Object[]{insets(chain.getArg(0), active), chain.getArg(1)};
                        }
                    } catch (ReflectiveOperationException | RuntimeException failure) {
                        Log.w(TAG, "VIEWPORT_CLIENT_INSETS_FAILED", failure);
                    }
                    return args == null ? chain.proceed() : chain.proceed(args);
                }));
    }

    private Object[] mapArguments(Class<?>[] parameters, XposedInterface.Chain chain, Active active)
            throws ReflectiveOperationException {
        Object[] args = new Object[parameters.length];
        for (int i = 0; i < args.length; i++) {
            Object argument = chain.getArg(i);
            args[i] = argument;
            if (argument == null) {
                continue;
            }
            if (parameters[i] == Configuration.class) {
                args[i] = configuration((Configuration) argument, active);
            } else if (parameters[i] == merged) {
                args[i] = merged(argument, active);
            } else if (parameters[i] == insetsState) {
                args[i] = insets(argument, active);
            }
        }
        return args;
    }

    private void installProcessHook(XposedModule module, List<XposedInterface.HookHandle> hooks)
            throws ReflectiveOperationException {
        Class<?> process = type("com.android.server.wm.WindowProcessController");
        Class<?> item = type("android.app.servertransaction.ConfigurationChangeItem");
        Field configActivity = ViewportServer.field(process, "mConfigActivityRecord");
        Field itemConfig = ViewportServer.field(item, "mConfiguration");
        Field deviceId = ViewportServer.field(item, "mDeviceId");
        var create = item.getDeclaredConstructor(Configuration.class, int.class);
        create.setAccessible(true);
        Method dispatch = ViewportServer.method(process, "scheduleClientTransactionItem",
                type("android.app.IApplicationThread"), type("android.app.servertransaction.ClientTransactionItem"));
        hooks.add(module.hook(dispatch).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object[] args = null;
                    try {
                        Object outgoing = chain.getArg(1);
                        Object source = configActivity.get(chain.getThisObject());
                        Active active = source == null || !item.isInstance(outgoing) ? null
                                : server.layoutForTask(activityTask.invoke(source));
                        if (active != null) {
                            Configuration mapped = configuration((Configuration) itemConfig.get(outgoing), active);
                            args = new Object[]{chain.getArg(0), create.newInstance(mapped, deviceId.getInt(outgoing))};
                        }
                    } catch (ReflectiveOperationException | RuntimeException failure) {
                        Log.w(TAG, "VIEWPORT_PROCESS_CONFIGURATION_FAILED", failure);
                    }
                    return args == null ? chain.proceed() : chain.proceed(args);
                }));
    }

    private void installWindowReplies(XposedModule module, List<XposedInterface.HookHandle> hooks)
            throws ReflectiveOperationException {
        Class<?> wm = type("com.android.server.wm.WindowManagerService");
        Class<?> replyType = type("android.view.WindowRelayoutResult");
        Class<?> addType = type("android.view.AddWindowResult");
        Field replyConfig = ViewportServer.field(replyType, "mergedConfiguration");
        Field replyInsets = ViewportServer.field(replyType, "insetsState");
        Field addedReply = ViewportServer.field(addType, "relayoutResult");
        int matched = 0;
        for (Method method : wm.getDeclaredMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (parameters.length < 2 || parameters[1] != clientWindow) {
                continue;
            }
            boolean add = method.getName().equals("addWindow") && method.getReturnType() == addType;
            int replyIndex = -1;
            if (method.getName().equals("relayoutWindow")) {
                for (int i = 2; i < parameters.length; i++) {
                    if (parameters[i] == replyType) {
                        replyIndex = i;
                        break;
                    }
                }
            }
            if (!add && replyIndex < 0) {
                continue;
            }
            matched++;
            int out = replyIndex;
            hooks.add(module.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            if (result instanceof Integer code && code < 0) {
                                return result;
                            }
                            Active active = server.layoutForWindow(chain.getArg(1));
                            Object reply = add ? (result == null ? null : addedReply.get(result)) : chain.getArg(out);
                            if (active != null && reply != null) {
                                Object state = replyInsets.get(reply);
                                Object mapped = insets(state, active);
                                if (mapped != state) {
                                    setInsets.invoke(state, mapped, true);
                                }
                                if (!add) {
                                    Object config = replyConfig.get(reply);
                                    updateMerged.invoke(config, merged(config, active));
                                }
                            }
                        } catch (ReflectiveOperationException | RuntimeException failure) {
                            Log.w(TAG, "VIEWPORT_WINDOW_LAYOUT_FAILED", failure);
                        }
                        return result;
                    }));
        }
        if (matched == 0) throw new NoSuchMethodException("Missing window replies");
    }

    void watchStopped(XposedModule module, List<XposedInterface.HookHandle> hooks) {
        try {
            // Android 17 adds HandoffActivityData. Only observe completion, never read the payload.
            Method stopped = ViewportServer.method(activity, "activityStopped", android.os.Bundle.class,
                    android.os.PersistableBundle.class, type("android.app.HandoffActivityData"), CharSequence.class);
            hooks.add(module.hook(stopped).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        if (server.hasActiveLayouts()) server.onActivityStopped(activityTask.invoke(chain.getThisObject()));
                        return result;
                    }));
            Log.i(TAG, "VIEWPORT_STOP_WATCH_READY");
        } catch (ReflectiveOperationException | RuntimeException | io.github.libxposed.api.error.HookFailedError e) {
            Log.w(TAG, "VIEWPORT_STOP_WATCH_UNAVAILABLE", e);
        }
    }

    private Active forActivity(Object token) throws ReflectiveOperationException {
        if (!(token instanceof IBinder binder) || !server.hasActiveLayouts()) {
            return null;
        }
        Object record = activityByToken.invoke(null, binder);
        return record == null ? null : server.layoutForTask(activityTask.invoke(record));
    }

    private Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    private static Rect copy(Rect rect) {
        return rect == null ? null : new Rect(rect);
    }

    private static Rect translated(Rect rect, int dx, int dy) {
        Rect shifted = copy(rect);
        if (shifted != null && !shifted.isEmpty()) {
            shifted.offset(dx, dy);
        }
        return shifted;
    }
}
