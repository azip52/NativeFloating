package io.github.azip52.nativefloating;

import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.util.Log;
import io.github.libxposed.api.XposedModule;

/** Entry point for NativeFloating in the verified Pixel Launcher process. */
public final class NativeFloatingModule extends XposedModule {
    private static final String PIXEL_LAUNCHER = "com.google.android.apps.nexuslauncher";
    private static final String TAG = "NativeFloating";
    private String processName;
    private boolean attempted;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        if (PIXEL_LAUNCHER.equals(processName)) {
            Log.i(TAG, "MODULE_LOADED sdk=" + Build.VERSION.SDK_INT);
        }
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        if (Build.VERSION.SDK_INT == 37) {
            ViewportServer.install(this, param.getClassLoader());
        }
    }

    @Override
    public synchronized void onPackageReady(PackageReadyParam param) {
        if (attempted || !PIXEL_LAUNCHER.equals(param.getPackageName())) {
            return;
        }
        String currentProcess = processName != null ? processName : Application.getProcessName();
        Log.i(TAG, "PACKAGE_READY process=" + currentProcess);
        if (Build.VERSION.SDK_INT != 37 || !PIXEL_LAUNCHER.equals(currentProcess)) {
            return;
        }
        int launcherFlags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        if ((param.getApplicationInfo().flags & launcherFlags) == 0) {
            return;
        }
        attempted = true;
        QuickstepProbe.install(this, param.getClassLoader(), message -> Log.i(TAG, message));
    }
}
