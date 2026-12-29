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
            top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeAlarmCategory(args);
            // 1.3.92: guest PendingIntents ARE proxied by
            // GetIntentSender (broadcast -> ProxyBroadcastReceiver,
            // service -> ProxyService, activity -> proxy activity,
            // each carrying the guest target + user id), so a host
            // alarm fires back into the guest, not misrouted to the
            // host. Swallowing every set() therefore broke guest
            // GMS checkin/MCS scheduling outright (-19 persists
            // after identity reset: new identity never checkins).
            // Forward only guest GMS/GSF alarms; other guests stay
            // swallowed to avoid wakeup churn across profiles.
            // callingPackage arg rewritten to host package so host
            // AlarmManagerService attribution/validation passes.
            String caller = top.niunaijun.blackbox.app.BActivityThread.getAppPackageName();
            if ("com.google.android.gms".equals(caller)
                    || "com.google.android.gsf".equals(caller)) {
                top.niunaijun.blackbox.utils.MethodParameterUtils.replaceFirstAppPkg(args);
                try {
                    Object result = method.invoke(who, args);
                    top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeCheckinTrigger(0);
                    // 1.3.93: precise target category + trigger
                    // delay bucket for the forwarded alarm.
                    top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeAlarmForward(args);
                    return result;
                } catch (Throwable failure) {
                    top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeCheckinTrigger(1);
                    return 0;
                }
            }
            top.niunaijun.blackbox.core.system.notification.NotificationChecks.probeCheckinTrigger(2);
            return 0;
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
