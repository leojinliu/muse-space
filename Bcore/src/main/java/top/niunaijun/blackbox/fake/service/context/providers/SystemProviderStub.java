package top.niunaijun.blackbox.fake.service.context.providers;

import android.os.IInterface;

import java.lang.reflect.Method;

import black.android.content.BRAttributionSource;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.utils.compat.ContextCompat;


public class SystemProviderStub extends ClassInvocationStub implements BContentProvider {
    private IInterface mBase;

    @Override
    public IInterface wrapper(IInterface contentProviderProxy, String appPkg) {
        mBase = contentProviderProxy;
        injectHook();
        return (IInterface) getProxyInvocation();
    }

    @Override
    protected Object getWho() {
        return mBase;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {

    }

    @Override
    protected void onBindMethod() {

    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if ("asBinder".equals(method.getName())) {
            return method.invoke(mBase, args);
        }
        
        String methodName = method.getName();
        // 1.3.88: Settings identity read path categories. Args
        // classified only (e.g. android_id key name); the value
        // returned is never read or recorded.
        try {
            if (args != null) for (Object a : args) {
                if (a instanceof android.net.Uri || a instanceof String)
                    top.niunaijun.blackbox.core.system.notification.NotificationChecks
                            .probeIdentityProvider(String.valueOf(a), methodName);
            }
        } catch (RuntimeException | LinkageError ignored) { }
        
        
        
        // 1.4.4: android_id presence category on the
        // Settings call path (guest Settings reads are
        // host-routed through this stub). Only whether the
        // returned value is present/absent is recorded;
        // the value is never logged or stored.
        final boolean androidIdCall = "call".equals(methodName)
                && argsContainAndroidId(args);
        if ("call".equals(methodName)) {
            
            if (args != null) {
                Class<?> attributionSourceClass = BRAttributionSource.getRealClass();
                for (int i = 0; i < args.length; i++) {
                    Object arg = args[i];
                    
                    if (arg != null && attributionSourceClass != null && 
                            arg.getClass().getName().equals(attributionSourceClass.getName())) {
                        ContextCompat.fixAttributionSourceState(arg, BlackBoxCore.getHostUid());
                    }
                }
            }
            Object result = method.invoke(mBase, args);
            if (androidIdCall) probeAndroidIdResult(result);
            return result;
        }
        
        
        if (args != null && args.length > 0) {
            Object arg = args[0];
            if (arg instanceof String) {
                String authority = (String) arg;
                
                if (!isSystemProviderAuthority(authority)) {
                    args[0] = BlackBoxCore.getHostPkg();
                }
            } else if (arg != null) {
                Class<?> attrSourceClass = BRAttributionSource.getRealClass();
                
                if (attrSourceClass != null && arg.getClass().getName().equals(attrSourceClass.getName())) {
                    ContextCompat.fixAttributionSourceState(arg, BlackBoxCore.getHostUid());
                }
            }
        }
        return method.invoke(mBase, args);
    }

    private static boolean argsContainAndroidId(Object[] args) {
        if (args == null) return false;
        for (Object a : args) {
            if (a instanceof String
                    && ((String) a).contains("android_id"))
                return true;
            if (a instanceof android.os.Bundle) {
                android.os.Bundle b = (android.os.Bundle) a;
                for (String k : b.keySet()) {
                    Object v = null;
                    try { v = b.get(k); }
                    catch (RuntimeException ignored) { }
                    if (v instanceof String
                            && ((String) v).contains("android_id"))
                        return true;
                }
            }
        }
        return false;
    }

    private static void probeAndroidIdResult(Object result) {
        int kind = 2;
        try {
            if (result instanceof android.os.Bundle) {
                Object v = ((android.os.Bundle) result)
                        .get("value");
                kind = v == null ? 1
                        : v.toString().isEmpty()
                                || "0".equals(v.toString()) ? 1 : 0;
            }
        } catch (RuntimeException | LinkageError ignored) { }
        try {
            top.niunaijun.blackbox.core.system.notification
                    .NotificationChecks
                    .probeAndroidIdPresence(kind);
        } catch (RuntimeException | LinkageError ignored) { }
    }

    private boolean isSystemProviderAuthority(String authority) {
        if (authority == null) return false;
        
        return authority.equals("settings") || 
               authority.equals("media") || 
               authority.equals("downloads") || 
               authority.equals("contacts") || 
               authority.equals("call_log") || 
               authority.equals("telephony") || 
               authority.equals("calendar") || 
               authority.equals("browser") || 
               authority.equals("user_dictionary") || 
               authority.equals("applications") ||
               authority.startsWith("com.android.") ||
               authority.startsWith("android.");
    }
}
