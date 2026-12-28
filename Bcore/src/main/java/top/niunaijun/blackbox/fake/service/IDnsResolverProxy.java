package top.niunaijun.blackbox.fake.service;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;

// 1.3.83: DNS category probe. This proxy previously returned null
// from getWho(), so injectHook() returned early and it was never
// installed. Now it resolves the real IDnsResolver and passes every
// call through untouched; getAddrInfo/query only record the hostname
// category (iid/fcm/mcs/google/other) and success/failure from the
// guest GMS process. The old fallback/rewriting hooks are removed so
// installing the proxy changes no DNS behaviour.
public class IDnsResolverProxy extends BinderInvocationStub {
    public static final String TAG = "IDnsResolverProxy";
    public static final String DNS_RESOLVER_SERVICE = "dnsresolver";

    public IDnsResolverProxy() {
        super(BRServiceManager.get().getService(DNS_RESOLVER_SERVICE));
    }

    @Override
    protected Object getWho() {
        try {
            Class<?> stub = Class.forName("android.net.IDnsResolver$Stub");
            Method asInterface = stub.getMethod("asInterface", android.os.IBinder.class);
            return asInterface.invoke(null,
                    BRServiceManager.get().getService(DNS_RESOLVER_SERVICE));
        } catch (Throwable e) {
            Slog.w(TAG, "getWho failed: " + e.getMessage());
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(DNS_RESOLVER_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // 1.3.84: final-result category. A non-null hook return is
    // not DNS success: an empty address/byte array is an empty
    // answer. 0 = non-empty, 1 = empty/null, 2 = exception.
    private static int outcome(Object result) {
        if (result == null) return 1;
        if (result instanceof Object[]) return ((Object[]) result).length > 0 ? 0 : 1;
        if (result instanceof byte[]) return ((byte[]) result).length > 0 ? 0 : 1;
        return 0;
    }

    private static String hostnameArg(Object[] args) {
        if (args != null) {
            for (Object arg : args) {
                if (arg instanceof String) return (String) arg;
            }
        }
        return null;
    }

    @ProxyMethod("getAddrInfo")
    public static class GetAddrInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String host = hostnameArg(args);
            try {
                Object result = method.invoke(who, args);
                NotificationChecks.probeDns(host, outcome(result));
                return result;
            } catch (Throwable e) {
                NotificationChecks.probeDns(host, 2);
                throw e;
            }
        }
    }

    @ProxyMethod("query")
    public static class Query extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String host = hostnameArg(args);
            try {
                Object result = method.invoke(who, args);
                NotificationChecks.probeDns(host, outcome(result));
                return result;
            } catch (Throwable e) {
                NotificationChecks.probeDns(host, 2);
                throw e;
            }
        }
    }
}
