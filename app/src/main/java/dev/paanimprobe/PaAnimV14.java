package dev.paanimprobe;

import android.util.Log;

import java.util.LinkedHashSet;
import java.util.Set;

import dev.paanimprobe.compat.XposedBridge;
import dev.paanimprobe.compat.XC_LoadPackage;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * libxposed API 102 入口（modern）。相比旧版的最大差别：
 *  1) 声明在 META-INF/xposed/{module.prop,java_init.list,scope.list}，module.prop 里 autoHotReload=true；
 *  2) 每个 hook 返回 HookHandle，可以随时 unhook；
 *  3) 框架热重载时会回调 onHotReloading / onHotReloaded —— 所以改代码只要重新安装 APK，
 *     已经在跑的 system_server / SystemUI / PA 会自动换成新代码，不需要重启手机。
 */
public final class PaAnimV14 extends XposedModule {

    private static final String TAG = XposedBridge.TAG;
    private static final String PA = "com.miui.personalassistant";
    private static final String QSB = "com.android.quicksearchbox";
    private static final String SYSTEMUI = "com.android.systemui";
    private static final String SYSTEM = "android";

    private static final Set<String> sInstalled = new LinkedHashSet<>();
    private static volatile ClassLoader sProcessLoader;
    private static volatile boolean sIsSystemServer;

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        XposedBridge.install(this);
        sIsSystemServer = param.isSystemServer();
        logMsg(Log.INFO, TAG, "onModuleLoaded process=" + param.getProcessName()
                + " systemServer=" + param.isSystemServer()
                + " api=" + getApiVersion()
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
    }

    @Override
    public void onSystemServerStarting(XposedModuleInterface.SystemServerStartingParam param) {
        XposedBridge.install(this);
        install(SYSTEM, param.getClassLoader(), "systemServerStarting");
    }

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        XposedBridge.install(this);
        install(param.getPackageName(), param.getDefaultClassLoader(), "packageLoaded");
    }

    @Override
    public boolean onHotReloading(XposedModuleInterface.HotReloadingParam param) {
        logMsg(Log.INFO, TAG, "onHotReloading: 摘除 " + XposedBridge.hookCount() + " 个 hook");
        try {
            HookV14E.releaseForHotReload();
        } catch (Throwable t) {
            logMsg(Log.WARN, TAG, "releaseForHotReload failed: " + t);
        }
        XposedBridge.unhookAll();
        sInstalled.clear();
        param.setSavedInstanceState(sProcessLoader);
        return true;
    }

    @Override
    public void onHotReloaded(XposedModuleInterface.HotReloadedParam param) {
        XposedBridge.install(this);
        sIsSystemServer = param.isSystemServer();
        String processName = param.getProcessName();
        String pkg = processName != null && processName.contains(":")
                ? processName.substring(0, processName.indexOf(':'))
                : processName;
        if ("system".equals(pkg) || "system_server".equals(pkg)) pkg = SYSTEM;
        logMsg(Log.INFO, TAG, "onHotReloaded process=" + processName
                + " saved=" + param.getSavedInstanceState()
                + " oldHooks=" + (param.getOldHookHandles() == null ? -1 : param.getOldHookHandles().size()));
        Object saved = param.getSavedInstanceState();
        ClassLoader reused = saved instanceof ClassLoader ? (ClassLoader) saved : null;
        install(pkg, reused != null ? reused : sProcessLoader, "hotReloaded");
    }
    private static ClassLoader resolveLoader(String probe, ClassLoader... candidates) {
        for (ClassLoader cl : candidates) {
            if (cl == null) continue;
            try {
                Class.forName(probe, false, cl);
                return cl;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String probeClassFor(String packageName) {
        if (SYSTEM.equals(packageName)) return "com.android.server.wm.ActivityStarterImpl";
        if (SYSTEMUI.equals(packageName)) return "com.android.wm.shell.recents.RecentsTransitionHandler";
        if (PA.equals(packageName)) return "com.miui.personalassistant.core.view.WidgetHostView";
        if (QSB.equals(packageName)) return "com.android.quicksearchbox.ui.recentapp.RecentAppIcon";
        return "java.lang.Object";
    }

    private static ClassLoader appProcessLoader() {
        try {
            Object at = Class.forName("android.app.ActivityThread")
                    .getMethod("currentActivityThread").invoke(null);
            if (at != null) {
                Object app = at.getClass().getMethod("getApplication").invoke(at);
                if (app instanceof android.content.Context) {
                    ClassLoader cl = ((android.content.Context) app).getClassLoader();
                    if (cl != null) return cl;
                }
                if (app != null) {
                    ClassLoader cl = app.getClass().getClassLoader();
                    if (cl != null) return cl;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ClassLoader systemServerLoader() {
        try {
            Object at = Class.forName("android.app.ActivityThread")
                    .getMethod("currentActivityThread").invoke(null);
            if (at != null) {
                Object ctx = at.getClass().getMethod("getSystemContext").invoke(at);
                if (ctx != null) {
                    // ContextImpl.mPackageInfo(LoadedApk).mClassLoader 才是 system_server 真正用的 loader
                    try {
                        java.lang.reflect.Field pf = ctx.getClass().getDeclaredField("mPackageInfo");
                        pf.setAccessible(true);
                        Object loadedApk = pf.get(ctx);
                        if (loadedApk != null) {
                            java.lang.reflect.Field cf = loadedApk.getClass().getDeclaredField("mClassLoader");
                            cf.setAccessible(true);
                            Object cl = cf.get(loadedApk);
                            if (cl instanceof ClassLoader) return (ClassLoader) cl;
                        }
                    } catch (Throwable ignored) {
                    }
                    ClassLoader cl = ctx.getClass().getClassLoader();
                    if (cl != null) return cl;
                }
            }
        } catch (Throwable ignored) {
        }
        return ClassLoader.getSystemClassLoader();
    }

    private void install(String packageName, ClassLoader providedLoader, String reason) {
        if (packageName == null) return;
        boolean first = !"hotReloaded".equals(reason);
        // system_server 只认 onSystemServerStarting 给的 loader；app 进程只认自己包名那次回调。
        // （实测 onPackageLoaded 在 system_server 里也会以 "android" 回调，且给的是无关 apk 的 loader）
        boolean isSystemTarget = SYSTEM.equals(packageName) || "system".equals(packageName)
                || "system_server".equals(packageName);
        if (sIsSystemServer != isSystemTarget) {
            logMsg(Log.DEBUG, TAG, "skip " + packageName + " (" + reason + ") in systemServer=" + sIsSystemServer);
            return;
        }
        if (sIsSystemServer && !"systemServerStarting".equals(reason) && !"hotReloaded".equals(reason)) {
            logMsg(Log.DEBUG, TAG, "skip " + packageName + " (" + reason + "): system_server 只从 onSystemServerStarting 安装");
            return;
        }
        // 框架给出的 loader 是唯一可靠来源（模块 loader 与目标进程隔离，看不到 vendor 类），
        // 所以只在首次加载或重新解析成功时记录，不允许被无效兜底值覆盖。
        String probe = probeClassFor(packageName);
        if (first && providedLoader != null && resolveLoader(probe, providedLoader) != null) {
            sProcessLoader = providedLoader;
        }
        ClassLoader chosen = resolveLoader(probe, providedLoader, sProcessLoader,
                sIsSystemServer ? null : appProcessLoader());
        if (chosen == null && sIsSystemServer) chosen = resolveLoader(probe, systemServerLoader());
        if (chosen != null && resolveLoader(probe, chosen) != null) {
            sProcessLoader = chosen;
        }
        if (chosen == null) {
            chosen = providedLoader != null ? providedLoader : sProcessLoader;
        }
        if (chosen == null) chosen = PaAnimV14.class.getClassLoader();
        logMsg(Log.INFO, TAG, "install " + packageName + " (" + reason + ") probe=" + probe
                + " resolved=" + (resolveLoader(probe, chosen) != null)
                + " loader=" + chosen.getClass().getName());
        boolean interesting = PA.equals(packageName) || QSB.equals(packageName) || SYSTEMUI.equals(packageName)
                || SYSTEM.equals(packageName) || "system".equals(packageName);
        if (!interesting) return;
        if (!sInstalled.add(packageName)) {
            logMsg(Log.DEBUG, TAG, "skip " + packageName + " (" + reason + ", already installed)");
            return;
        }
        try {
            new HookV14E().handleLoadPackage(new XC_LoadPackage.LoadPackageParam(packageName, chosen));
        } catch (Throwable t) {
            sInstalled.remove(packageName);
            logMsg(Log.ERROR, TAG, "install failed for " + packageName + ": " + t);
        }
    }

    private void logMsg(int priority, String tag, String message) {
        try {
            logMsg(priority, tag, message, (Throwable) null);
        } catch (Throwable ignored) {
        }
    }

    private void logMsg(int priority, String tag, String message, Throwable failure) {
        try {
            if (failure == null) super.log(priority, tag, message);
            else super.log(priority, tag, message, failure);
        } catch (Throwable ignored) {
        }
    }
}
