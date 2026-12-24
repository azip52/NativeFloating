package io.github.azip52.nativefloating;

import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.util.Log;
import io.github.libxposed.api.XposedModule;

/** Entry point for the Pixel Launcher gesture compatibility build. */
public final class NativeFloatingModule extends XposedModule {
    private static final String PIXEL_LAUNCHER = "com.google.android.apps.nexuslauncher";
    private static final String TAG = "NativeFloating";
    private boolean isPixelLauncher;
    private boolean attempted;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        isPixelLauncher = Build.VERSION.SDK_INT == 37
                && !param.isSystemServer()
                && PIXEL_LAUNCHER.equals(param.getProcessName());
    }

    @Override
    public synchronized void onPackageLoaded(PackageLoadedParam param) {
        if (attempted || !isPixelLauncher || !param.isFirstPackage()
                || !PIXEL_LAUNCHER.equals(param.getPackageName())) {
            return;
        }
        int launcherFlags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        if ((param.getApplicationInfo().flags & launcherFlags) == 0) {
            return;
        }
        attempted = true;
        QuickstepProbe.install(this, param.getDefaultClassLoader(), message -> log(Log.INFO, TAG, message));
    }
}
