package top.niunaijun.blackbox.fake.service.context.providers;

import android.os.IInterface;

import java.lang.reflect.Method;

import black.android.content.BRAttributionSource;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.utils.compat.ContextCompat;
import top.niunaijun.blackbox.utils.Slog;
import android.os.Bundle;
import top.niunaijun.blackbox.utils.AttributionSourceUtils;


public class ContentProviderStub extends ClassInvocationStub implements BContentProvider {
    public static final String TAG = "ContentProviderStub";
    private IInterface mBase;
    private String mAppPkg;

    public IInterface wrapper(final IInterface contentProviderProxy, final String appPkg) {
        mBase = contentProviderProxy;
        mAppPkg = appPkg;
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
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if ("asBinder".equals(method.getName())) {
            return method.invoke(mBase, args);
        }
        
        
        String methodName = method.getName();
        // 1.3.88: identity read path categories (GSF/settings).
        // Args are classified only; values never recorded.
        try {
            if (args != null) for (Object a : args) {
                if (a instanceof android.net.Uri || a instanceof String)
                    top.niunaijun.blackbox.core.system.notification.NotificationChecks
                            .probeIdentityProvider(String.valueOf(a), methodName);
            }
        } catch (RuntimeException | LinkageError ignored) { }

        // 1.4.3: GServices completion-layer categories,
        // classified BEFORE the arg rewrite below (rewritten
        // strings may no longer match what was requested).
        // Categories only; values/cursor contents never read.
        final int gsfOp = gservicesOp(methodName, args);
        final int gsfKey = gsfOp >= 0 ? gservicesKeyCategory(args) : 4;

        // ContentResolver uses openAssetFile for "rw" and openTypedAssetFile
        // for reads. Their mode/MIME arguments must reach the provider intact.
        // Before AttributionSource, only the leading String was the caller.
        if ("openFile".equals(methodName) || "openAssetFile".equals(methodName)
                || "openTypedAssetFile".equals(methodName)) {
            if (args != null && args.length > 0 && args[0] instanceof String
                    && method.getParameterTypes()[0] == String.class) {
                args[0] = mAppPkg;
            }
            AttributionSourceUtils.fixAttributionSourceInArgs(args);
        } else if ("call".equals(methodName)) {
            
            AttributionSourceUtils.fixAttributionSourceInArgs(args);
        } else {
            
            if (args != null && args.length > 0) {
                for (int i = 0; i < args.length; i++) {
                    Object arg = args[i];
                    if (arg instanceof String) {
                        String strArg = (String) arg;
                        
                        if (!isSystemProviderAuthority(strArg)) {
                            
                            args[i] = mAppPkg;
                        }
                    }
                }
                
                AttributionSourceUtils.fixAttributionSourceInArgs(args);
            }
        }
        
        
        methodName = method.getName();
        if (methodName.equals("query") || methodName.equals("insert") || 
            methodName.equals("update") || methodName.equals("delete") || 
            methodName.equals("bulkInsert") || methodName.equals("call")) {
            
            
            try {
                Object result = method.invoke(mBase, args);
                probeGservices(gsfOp, gsfKey, result == null ? 0 : 1);
                return result;
            } catch (Throwable e) {
                probeGservices(gsfOp, gsfKey, 2);
                Throwable cause = e.getCause();
                if (isUidMismatchError(cause)) {
                    Slog.w(TAG, "UID mismatch in ContentProvider call, returning safe default: " + cause.getMessage());
                    return getSafeDefaultValue(methodName, method.getReturnType());
                } else if (cause instanceof RuntimeException) {
                    String message = cause.getMessage();
                    if (message != null && (message.contains("uid") || message.contains("permission"))) {
                        Slog.w(TAG, "Permission/UID error in ContentProvider call, returning safe default: " + message);
                        return getSafeDefaultValue(methodName, method.getReturnType());
                    }
                }
                
                
                if (methodName.equals("call")) {
                    Slog.w(TAG, "Error in call method, returning safe default: " + e.getMessage());
                    return getSafeDefaultValue(methodName, method.getReturnType());
                }
                
                throw e.getCause();
            }
        }
        
        
        try {
            return method.invoke(mBase, args);
        } catch (Throwable e) {
            
            Throwable cause = e.getCause();
            if (isUidMismatchError(cause)) {
                Slog.w(TAG, "UID mismatch in " + methodName + ", returning safe default: " + cause.getMessage());
                return getSafeDefaultValue(methodName, method.getReturnType());
            }
            throw e.getCause();
        }
    }
    
    // 1.4.3 helpers: category classification only. Key names
    // are hypotheses (GSF gservices); unrecognized stays
    // unknown (4), never counted as absent.
    private static void probeGservices(int op, int key, int result) {
        if (op < 0) return;
        try {
            top.niunaijun.blackbox.core.system.notification
                    .NotificationChecks.probeGservicesProvider(
                            op, key, result);
        } catch (RuntimeException | LinkageError ignored) { }
    }

    private static int gservicesOp(String methodName, Object[] args) {
        int op = "query".equals(methodName) ? 0
                : "insert".equals(methodName) || "update".equals(methodName)
                        || "delete".equals(methodName)
                        || "bulkInsert".equals(methodName) ? 1
                : "call".equals(methodName) ? 2 : -1;
        if (op < 0 || args == null) return -1;
        for (Object a : args) {
            // Uri authority is authoritative; a bare String
            // only counts for call() (authority parameter),
            // otherwise the calling package would match.
            String s = a instanceof android.net.Uri
                    ? ((android.net.Uri) a).getAuthority()
                    : op == 2 && a instanceof String ? (String) a : null;
            if (s != null && (s.contains("gservices")
                    || s.contains("com.google.android.gsf")))
                return op;
        }
        return -1;
    }

    private static int keyCategoryOf(String s) {
        if (s == null) return 4;
        String v = s.toLowerCase(java.util.Locale.US);
        if (v.contains("android_id")) return 0;
        if (v.contains("security_token")) return 1;
        if (v.contains("checkin_enabled")) return 2;
        if (v.contains("checkin")) return 3;
        return 4;
    }

    private static int gservicesKeyCategory(Object[] args) {
        int best = 4;
        if (args == null) return best;
        for (Object a : args) {
            if (a instanceof android.net.Uri) {
                best = Math.min(best, keyCategoryOf(
                        ((android.net.Uri) a).getPath()));
            } else if (a instanceof String) {
                best = Math.min(best, keyCategoryOf((String) a));
            } else if (a instanceof String[]) {
                for (String s : (String[]) a)
                    best = Math.min(best, keyCategoryOf(s));
            } else if (a instanceof android.content.ContentValues) {
                for (String k : ((android.content.ContentValues) a)
                        .keySet())
                    best = Math.min(best, keyCategoryOf(k));
            } else if (a instanceof android.content.ContentValues[]) {
                for (android.content.ContentValues cv
                        : (android.content.ContentValues[]) a)
                    if (cv != null)
                        for (String k : cv.keySet())
                            best = Math.min(best, keyCategoryOf(k));
            } else if (a instanceof Bundle) {
                Bundle b = (Bundle) a;
                for (String k : b.keySet()) {
                    best = Math.min(best, keyCategoryOf(k));
                    Object v = null;
                    try { v = b.get(k); } catch (RuntimeException ignored) { }
                    if (v instanceof String)
                        best = Math.min(best, keyCategoryOf((String) v));
                    else if (v instanceof String[])
                        for (String s : (String[]) v)
                            best = Math.min(best, keyCategoryOf(s));
                }
            }
            if (best == 0) return 0;
        }
        return best;
    }

    private Object getSafeDefaultValue(String methodName) {
        switch (methodName) {
            case "query":
                return null; 
            case "insert":
                return null; 
            case "update":
            case "delete":
                return 0; 
            case "bulkInsert":
                return 0; 
            case "call":
                return new Bundle(); 
            case "getType":
                return null; 
            case "openFile":
                return null; 
            case "openAssetFile":
                return null; 
            default:
                return null; 
        }
    }

    private boolean isSystemProviderAuthority(String authority) {
        if (authority == null) return false;
        
        
        return authority.equals("settings") || 
               authority.equals("settings_global") || 
               authority.equals("settings_system") || 
               authority.equals("settings_secure") ||
               authority.equals("media") ||
               authority.equals("telephony") ||
               authority.startsWith("android.provider.Settings");
    }
    
    
    private boolean isUidMismatchError(Throwable error) {
        if (error == null) return false;
        
        String message = error.getMessage();
        if (message == null) return false;
        
        
        return message.contains("Calling uid") && 
               message.contains("doesn't match source uid") ||
               message.contains("uid") && 
               message.contains("permission") ||
               message.contains("SecurityException") ||
               message.contains("UID mismatch");
    }
    
    
    private Object getSafeDefaultValue(String methodName, Class<?> returnType) {
        if (returnType == null) {
            return getSafeDefaultValue(methodName);
        }
        
        
        if (returnType == String.class) {
            return "true"; 
        } else if (returnType == int.class || returnType == Integer.class) {
            return 1; 
        } else if (returnType == long.class || returnType == Long.class) {
            return 1L; 
        } else if (returnType == float.class || returnType == Float.class) {
            return 1.0f; 
        } else if (returnType == boolean.class || returnType == Boolean.class) {
            return true; 
        } else if (returnType == Bundle.class) {
            return new Bundle(); 
        }
        
        
        return getSafeDefaultValue(methodName);
    }

    
    private void fixAttributionSourceUid(Object attributionSource) {
        try {
            if (attributionSource == null) return;
            
            Class<?> attributionSourceClass = attributionSource.getClass();
            
            
            try {
                java.lang.reflect.Field uidField = attributionSourceClass.getDeclaredField("mUid");
                uidField.setAccessible(true);
                uidField.set(attributionSource, BlackBoxCore.getHostUid());
                Slog.d(TAG, "Fixed AttributionSource UID via field access");
            } catch (NoSuchFieldException e) {
                
                try {
                    java.lang.reflect.Field uidField = attributionSourceClass.getDeclaredField("uid");
                    uidField.setAccessible(true);
                    uidField.set(attributionSource, BlackBoxCore.getHostUid());
                    Slog.d(TAG, "Fixed AttributionSource UID via alternative field");
                } catch (NoSuchFieldException e2) {
                    
                    try {
                        java.lang.reflect.Method setUidMethod = attributionSourceClass.getDeclaredMethod("setUid", int.class);
                        setUidMethod.setAccessible(true);
                        setUidMethod.invoke(attributionSource, BlackBoxCore.getHostUid());
                        Slog.d(TAG, "Fixed AttributionSource UID via setter method");
                    } catch (Exception e3) {
                        Slog.w(TAG, "Could not fix AttributionSource UID: " + e3.getMessage());
                    }
                }
            }
            
            
            try {
                java.lang.reflect.Field packageField = attributionSourceClass.getDeclaredField("mPackageName");
                packageField.setAccessible(true);
                packageField.set(attributionSource, mAppPkg);
                Slog.d(TAG, "Fixed AttributionSource package name");
            } catch (Exception e) {
                
            }
            
        } catch (Exception e) {
            Slog.w(TAG, "Error fixing AttributionSource UID: " + e.getMessage());
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
