package top.niunaijun.blackbox.fake.service;

import android.content.Context;

import black.android.os.BRIPowerManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.service.base.ValueMethodProxy;


public class IPowerManagerProxy extends BinderInvocationStub {
    public IPowerManagerProxy() {
        super(BRServiceManager.get().getService(Context.POWER_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIPowerManagerStub.get().asInterface(BRServiceManager.get().getService(Context.POWER_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.POWER_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // 1.3.77: pass wakelocks through for the GMS caller only (MCS needs
    // a real partial wakelock to process incoming messages; swallowing
    // every acquire may starve it). The guest package argument is
    // rewritten to the host package so PowerManagerService uid/package
    // validation passes; any failure falls back to the old swallow and
    // is probed. Release/update pass through on the same terms so a
    // passed acquire is always releasable. Non-GMS guests unchanged.
    // Power bound: the lock binder lives in the guest slot process, so
    // slot death releases it in PowerManagerService; client-side
    // acquire(timeout) releases stay in guest code and now reach the
    // host through the release pass-through. No new always-on path.
    private static boolean gmsCaller() {
        try {
            return "com.google.android.gms".equals(BActivityThread.getAppPackageName());
        } catch (RuntimeException | LinkageError ignored) { return false; }
    }

    private static Object passWakeLock(Object who, java.lang.reflect.Method method,
                                       Object[] args, boolean acquire) {
        if (!gmsCaller()) return 0;
        Object[] rewritten = args == null ? null : args.clone();
        if (rewritten != null) {
            String guest = BActivityThread.getAppPackageName();
            String host = BlackBoxCore.getHostPkg();
            for (int i = 0; i < rewritten.length; i++)
                if (guest != null && guest.equals(rewritten[i])) rewritten[i] = host;
        }
        try {
            Object result = method.invoke(who, rewritten);
            if (acquire) top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeWakePass(true);
            return result;
        } catch (Exception | LinkageError e) {
            if (acquire) top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeWakePass(false);
            return 0;
        }
    }

    private static class AcquireWakeLock extends ValueMethodProxy {
        AcquireWakeLock(String name) { super(name, 0); }
        @Override
        protected Object hook(Object who, java.lang.reflect.Method method, Object[] args) throws Throwable {
            top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeWakeLockAcquire();
            return passWakeLock(who, method, args, true);
        }
    }

    private static class ReleaseWakeLock extends ValueMethodProxy {
        ReleaseWakeLock(String name) { super(name, 0); }
        @Override
        protected Object hook(Object who, java.lang.reflect.Method method, Object[] args) throws Throwable {
            return passWakeLock(who, method, args, false);
        }
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new AcquireWakeLock("acquireWakeLock"));
        addMethodHook(new AcquireWakeLock("acquireWakeLockWithUid"));
        addMethodHook(new ReleaseWakeLock("releaseWakeLock"));
        addMethodHook(new ReleaseWakeLock("updateWakeLockWorkSource"));
        addMethodHook(new ValueMethodProxy("isWakeLockLevelSupported", true));
    }
}
