package io.github.liuran001.mmliquidglass

import android.app.Activity
import android.app.Instrumentation

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

import java.lang.reflect.Executable
import java.lang.reflect.Method

class LiquidGlassModule : XposedModule() {

    companion object {
        @JvmField
        val TAG: String = "LiquidGlass"

        /** The app this process belongs to; null until onModuleLoaded resolves it. */
        @Volatile
        private var sApp: HostApp? = null

        @Volatile
        private var sResumeHits: Int = 0

        @Volatile
        private var sSelf: LiquidGlassModule? = null

        @JvmStatic
        fun app(): HostApp? {
            return sApp
        }

        /** Hooks an executable, running fn AFTER the original and ignoring its result. */
        @JvmStatic
        fun hookAfter(ex: Executable, fn: AfterCallback) {
            val self = sSelf
            if (self == null) {
                throw IllegalStateException("module instance not attached yet")
            }
            self.hook(ex)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        try {
                            fn.after(chain)
                        } catch (t: Throwable) {
                            logErr("after-hook failed", t)
                        }
                        result
                    }
        }

        /**
         * Hooks an executable, handing the callback the whole call chain so it can
         * rewrite arguments, substitute a result, or drop the call outright.
         *
         * <p>PROTECTIVE like {@link #hookAfter}: a throw out of the callback must
         * never surface in the host's own frame. The chain here wraps app calls
         * that legitimately throw — ViewPager2 rejects setCurrentItem mid
         * fake-drag — and reflection would repackage that as an
         * InvocationTargetException the app has no catch for.
         */
        @JvmStatic
        fun hookIntercept(ex: Executable, fn: InterceptCallback) {
            val self = sSelf
            if (self == null) {
                throw IllegalStateException("module instance not attached yet")
            }
            self.hook(ex)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(fn::intercept)
        }

        @JvmStatic
        fun log(prio: Int, msg: String) {
            android.util.Log.println(prio, TAG, msg)
        }

        @JvmStatic
        fun logErr(msg: String, t: Throwable?) {
            android.util.Log.e(TAG, msg, t)
        }
    }

    init {
        sSelf = this
    }

    interface InterceptCallback {
        @Throws(Throwable::class)
        fun intercept(chain: XposedInterface.Chain): Any?
    }

    interface AfterCallback {
        @Throws(Throwable::class)
        fun after(chain: XposedInterface.Chain)
    }

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        val proc = param.getProcessName()
        log(android.util.Log.INFO, "onModuleLoaded process=" + proc
                + " api=" + getApiVersion()
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion())
        // Both targets are heavily multi-process (:push, :tools, :MSF,
        // :appbrandX, ...). The home screen lives in the main process only,
        // whose name is the package name; everything else detaches.
        val app = HostApp.forProcess(proc)
        if (app == null) {
            log(android.util.Log.INFO, "not a main process we dress up, detach")
            detach()
            return
        }
        sApp = app
        try {
            val callOnResume = Instrumentation::class.java.getMethod(
                    "callActivityOnResume", Activity::class.java)
            hook(callOnResume)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        try {
                            val arg0 = chain.getArg(0)
                            if (arg0 is Activity) {
                                val activity = arg0
                                val name = arg0.javaClass.getName()
                                if (app.launcherActivity == name) {
                                    GlassConfig.load(activity)
                                    sResumeHits++
                                    if (sResumeHits <= 3 || sResumeHits % 20 == 0) {
                                        log(android.util.Log.INFO,
                                                "home activity onResume #" + sResumeHits)
                                    }
                                    LiquidGlassInstaller.scheduleInstall(activity)
                                }
                            }
                        } catch (t: Throwable) {
                            logErr("resume hook error", t)
                        }
                        result
                    }
            log(android.util.Log.INFO, "hooked Instrumentation.callActivityOnResume for "
                    + app + " (" + app.launcherActivity + ")")
        } catch (t: Throwable) {
            logErr("install resume hook failed", t)
        }
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        val app = HostApp.forPackage(param.getPackageName())
        if (app == null || !param.isFirstPackage()) {
            return
        }
        sApp = app
        log(android.util.Log.INFO, "target package loaded: " + app
                + " classLoader=" + param.getDefaultClassLoader())
        // The tab bar bridge needs the app's own classes, so it can only be
        // wired once the app class loader exists.
        TabBarBridge.install(app, param.getDefaultClassLoader())
    }
}
