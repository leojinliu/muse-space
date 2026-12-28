package top.niunaijun.blackbox.fake.service;

import android.content.Context;

import java.lang.reflect.Method;

import black.android.app.BRIAlarmManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;


public class IAlarmManagerProxy extends BinderInvocationStub {

    public IAlarmManagerProxy() {
        super(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIAlarmManagerStub.get().asInterface(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.ALARM_SERVICE);
    }

    @ProxyMethod("set")
    public static class Set extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeAlarmSet();
            // 1.3.78: category probe only, still swallowed. Guest
            // PendingIntents are not proxied anywhere in this codebase,
            // so passing the alarm to the host would fire it as the host
            // uid at a guest component that never routes back into the
            // guest -- wakeups with no delivery, across all profiles.
            // MCS heartbeat/reconnect reliance is measured first via
            // wakeup/interval categories.
            top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeAlarmCategory(args);
            return 0;
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
