package io.github.azip52.nativefloating;

import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.IBinder;
import android.view.Display;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/** Launcher-side Android task bindings. The coordinator owns policy and operation lifetimes. */
record TaskPlatform(Method getService, Method getTasks, Method isInLockTaskMode, Method setFocusedTask,
        Field taskId, Field token, Field displayId, Field userId, Field topActivity,
        Field isRunning, Field isResizeable, Field supportsMultiWindow, Field isFocused, Field isVisible,
        Field configuration, Field windowConfiguration, Method getWindowingMode, Method getActivityType,
        Method getBounds, Method isAlwaysOnTop,
        Method asBinder, Constructor<?> newTransaction, Constructor<?> newOrganizer,
        Method setWindowingMode, Method setBounds, Method setAlwaysOnTop, Method reorder,
        Method startTransition, Method applyTransaction) {

    static TaskPlatform resolve(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> taskManager = Class.forName("android.app.ActivityTaskManager", false, loader);
        Class<?> service = Class.forName("android.app.IActivityTaskManager", false, loader);
        Class<?> task = Class.forName("android.app.TaskInfo", false, loader);
        Class<?> config = Class.forName("android.app.WindowConfiguration", false, loader);
        Class<?> token = Class.forName("android.window.WindowContainerToken", false, loader);
        Class<?> transaction = Class.forName("android.window.WindowContainerTransaction", false, loader);
        Class<?> organizer = Class.forName("android.window.WindowOrganizer", false, loader);
        return new TaskPlatform(taskManager.getMethod("getService"),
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
        return (List<?>) getTasks.invoke(service(), 32, false, false, Display.DEFAULT_DISPLAY);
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
