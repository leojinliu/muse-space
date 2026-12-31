package top.niunaijun.blackbox.fake.service;

import android.Manifest;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client;
import android.app.ActivityManager;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.IIntentReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Objects;

import black.android.app.BRActivityManagerNative;
import black.android.app.BRActivityManagerOreo;
import black.android.app.BRLoadedApkReceiverDispatcher;
import black.android.app.BRLoadedApkReceiverDispatcherInnerReceiver;
import black.android.app.BRLoadedApkServiceDispatcher;
import black.android.app.BRLoadedApkServiceDispatcherInnerConnection;
import black.android.content.BRContentProviderNative;
import black.android.content.pm.BRUserInfo;
import black.android.util.BRSingleton;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.entity.am.RunningAppProcessInfo;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.fake.delegate.ContentProviderDelegate;
import top.niunaijun.blackbox.fake.delegate.SpaceLookupWindow;
import top.niunaijun.blackbox.fake.delegate.SpaceSenderScope;
import top.niunaijun.blackbox.fake.delegate.InnerReceiverDelegate;
import top.niunaijun.blackbox.fake.delegate.ServiceConnectionDelegate;
import top.niunaijun.blackbox.fake.frameworks.BActivityManager;
import top.niunaijun.blackbox.fake.frameworks.BPackageManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ScanClass;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.context.providers.ContentProviderStub;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;
import top.niunaijun.blackbox.utils.compat.TaskDescriptionCompat;
import top.niunaijun.blackbox.utils.Slog;

import static android.content.Context.RECEIVER_EXPORTED;
import static android.content.Context.RECEIVER_NOT_EXPORTED;
import static android.content.pm.PackageManager.GET_META_DATA;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;


@ScanClass(ActivityManagerCommonProxy.class)
public class IActivityManagerProxy extends ClassInvocationStub {
    public static final String TAG = "ActivityManagerStub";

    @Override
    protected Object getWho() {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        return BRSingleton.get(iActivityManager).get();
    }

    @Override
    protected void inject(Object base, Object proxy) {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        BRSingleton.get(iActivityManager)._set_mInstance(proxy);
    }

    @Override
    public boolean isBadEnv() {
        return getProxyInvocation() != getWho();
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new PkgMethodProxy("getAppStartMode"));
        addMethodHook(new PkgMethodProxy("setAppLockedVerifying"));
        addMethodHook(new PkgMethodProxy("reportJunkFromApp"));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String methodName = method.getName();
        SpaceLookupWindow match = "getInfoForIntentSender".equals(methodName)
                ? SpaceSenderScope.observe(args) : null;
        final Object result;
        try {
            result = super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            Slog.w(TAG, "ActivityManager invoke: SecurityException in " + methodName + ", returning safe default", e);
            
            
            if (methodName.startsWith("set") || methodName.startsWith("update")) {
                return null; 
            } else if (methodName.startsWith("get") || methodName.startsWith("query")) {
                return null; 
            } else if (methodName.startsWith("start") || methodName.startsWith("bind")) {
                return false; 
            } else if (methodName.startsWith("stop") || methodName.startsWith("unbind")) {
                return true; 
            } else {
                return null; 
            }
        } catch (Exception e) {
            Slog.e(TAG, "ActivityManager invoke: Unexpected error in " + method.getName(), e);
            return super.invoke(proxy, method, args);
        }
        // Outside the proxy retry block: tracing must never repeat a system call.
        if (match != null) match.creatorResult(result);
        return result;
    }

    @ProxyMethod("getContentProvider")
    public static class GetContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int authIndex = getAuthIndex();
            Object auth = args[authIndex];
            Object content = null;

            if (auth instanceof String) {
                if (ProxyManifest.isProxy((String) auth)) {
                    return method.invoke(who, args);
                }

                if (BuildCompat.isQ()) {
                    args[1] = BlackBoxCore.getHostPkg();
                }

                // Only the private read-only relay. Never fall through to arbitrary host providers.
                if ((BlackBoxCore.getHostPkg() + ".blackbox.attachments").equals(auth)) {
                    if (!"com.facebook.aura".equals(BActivityThread.getAppPackageName())) return null;
                    Object holder = method.invoke(who, args);
                    if (holder != null) ContentProviderDelegate.update(holder, (String) auth);
                    return holder;
                }
                if (auth.equals("settings")
                        || auth.equals("media")
                        || auth.equals("telephony")
                        || ((String) auth).contains("com.google.android.gms")
                        || ((String) auth).contains("com.android.vending")
                        // 1.3.90: com.google.android.gsf authority
                        // intentionally NOT host-routed. Guest GSF
                        // is installed per profile; forcing host
                        // GServices made guest GMS read host
                        // checkin identity against guest state
                        // (c2dm -19 AUTHENTICATION_FAILED).
                        || auth.equals("com.google.android.gms.chimera")
                        || auth.equals("com.huawei.android.launcher.settings")
                        || auth.equals("com.hihonor.android.launcher.settings")) {
                    try {
                        content = method.invoke(who, args);
                        ContentProviderDelegate.update(content, (String) auth);
                        // 1.3.80: GSF/GMS provider outcome (enum only).
                        NotificationChecks.probeGsfProvider((String) auth,
                                content == null ? 1 : 0);
                        return content;
                    } catch (Throwable t) {
                        Throwable cause = (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null)
                                ? t.getCause() : t;
                        if (cause instanceof SecurityException) {
                            NotificationChecks.probeGsfProvider((String) auth, 2);
                            Slog.w(TAG, "GetContentProvider: permission denied for host provider " + auth + ", returning null");
                            return null;
                        }
                        throw t;
                    }
                } else {
                    

                    boolean isGsf = ((String) auth).contains("com.google.android.gsf")
                            || ((String) auth).contains("gservices");
                    Object[] hostArgs = args.clone();
                    ProviderInfo providerInfo = BlackBoxCore.getBPackageManager()
                            .resolveContentProvider(
                                    (String) auth, GET_META_DATA, BActivityThread.getUserId());
                    if (providerInfo == null) {
                        if (isGsf) {
                            // Guest GSF unresolved: host fallback
                            // keeps the old behaviour instead of
                            // breaking the caller outright.
                            NotificationChecks.probeGsfRoute(1);
                            Object host = method.invoke(who, hostArgs);
                            ContentProviderDelegate.update(host, (String) auth);
                            return host;
                        }
                        NotificationChecks.probeGsfProvider((String) auth, 1);
                        return null;
                    }

                    
                    IBinder providerBinder = null;
                    boolean sameProcess = false;
                    if (BActivityThread.getAppPid() != -1) {
                        AppConfig appConfig = BlackBoxCore.getBActivityManager()
                                .initProcess(
                                        providerInfo.packageName,
                                        providerInfo.processName,
                                        BActivityThread.getUserId());
                        if (appConfig.bpid != BActivityThread.getAppPid()) {
                            providerBinder = BlackBoxCore.getBActivityManager()
                                    .acquireContentProviderClient(providerInfo);
                        } else {
                            sameProcess = true;
                        }
                        args[authIndex] = ProxyManifest.getProxyAuthorities(appConfig.bpid);
                        args[getUserIndex()] = BlackBoxCore.getHostUserId();
                    }
                    if (providerBinder == null) {
                        if (isGsf) {
                            // 1.3.91: kind 3 separates same-process
                            // provider from unresolved guest GSF.
                            NotificationChecks.probeGsfRoute(sameProcess ? 3 : 1);
                            Object host = method.invoke(who, hostArgs);
                            ContentProviderDelegate.update(host, (String) auth);
                            return host;
                        }
                        NotificationChecks.probeGsfProvider((String) auth, 1);
                        return null;
                    }
                    NotificationChecks.probeGsfProvider((String) auth, 3);
                    if (isGsf) NotificationChecks.probeGsfRoute(0);

                    content = method.invoke(who, args);
                    Reflector.with(content).field("info").set(providerInfo);
                    Reflector.with(content)
                            .field("provider")
                            .set(
                                    new ContentProviderStub()
                                            .wrapper(
                                                    BRContentProviderNative.get().asInterface(providerBinder),
                                                    providerInfo.packageName));
                }

                return content;
            }
            return method.invoke(who, args);
        }

        protected int getAuthIndex() {
            
            if (BuildCompat.isQ()) {
                return 2;
            } else {
                return 1;
            }
        }

        protected int getUserIndex() {
            return getAuthIndex() + 1;
        }
    }

    private static boolean registrationRequest(Intent intent) {
        if (intent == null) return false;
        ComponentName component = intent.getComponent();
        return NotificationChecks.registration(intent.getAction(),
                component == null ? intent.getPackage() : component.getPackageName());
    }

    @ProxyMethod("startService")
    public static class StartService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[1];
            boolean registration = registrationRequest(intent);
            if (registration) NotificationChecks.client(Client.registration_start);
            if (intent != null && (registration || NotificationChecks.knownRegistrationAction(intent.getAction())))
                NotificationChecks.Registration.request(intent.getAction(), "start");
            if (intent != null) NotificationChecks.Registration.outgoing(intent.getAction(),
                    intent.getComponent() == null ? intent.getPackage() : intent.getComponent().getPackageName(),true);
            // 1.3.78: checkin/MCS/GSF start category (enum only).
            if (intent != null) NotificationChecks.probeGmsService(
                    intent.getComponent() == null ? intent.getPackage() : intent.getComponent().getPackageName(),
                    intent.getComponent() == null ? null : intent.getComponent().getClassName(),
                    intent.getAction(), true, false);
            String resolvedType = (String) args[2];
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, BActivityThread.getUserId());
            if (resolveInfo == null) {
                return method.invoke(who, args);
            }

            int requireForegroundIndex = getRequireForeground();
            boolean requireForeground = false;
            if (requireForegroundIndex != -1) {
                requireForeground = (boolean) args[requireForegroundIndex];
            }
            return BlackBoxCore.getBActivityManager().startService(intent, resolvedType, requireForeground, BActivityThread.getUserId());
        }

        public int getRequireForeground() {
            if (BuildCompat.isOreo()) {
                return 3;
            }
            return -1;
        }
    }

    @ProxyMethod("stopService")
    public static class StopService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Intent intent = (Intent) args[1];
                String resolvedType = (String) args[2];
                
                                        
                        if (intent != null && intent.getComponent() != null) {
                            String servicePackage = intent.getComponent().getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopService: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning false");
                                return false;
                            }
                        }
                
                return BlackBoxCore.getBActivityManager().stopService(intent, resolvedType, BActivityThread.getUserId());
            } catch (SecurityException e) {
                Slog.w(TAG, "StopService: SecurityException caught, returning false", e);
                return false;
            } catch (Exception e) {
                Slog.e(TAG, "StopService: Error stopping service", e);
                return false;
            }
        }
    }

    @ProxyMethod("stopServiceToken")
    public static class StopServiceToken extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                ComponentName componentName = (ComponentName) args[0];
                IBinder token = (IBinder) args[1];
                
                                        
                        if (componentName != null) {
                            String servicePackage = componentName.getPackageName();
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopServiceToken: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning true");
                                return true;
                            }
                        }
                
                BlackBoxCore.getBActivityManager().stopServiceToken(componentName, token, BActivityThread.getUserId());
                return true;
            } catch (SecurityException e) {
                Slog.w(TAG, "StopServiceToken: SecurityException caught, returning true", e);
                return true;
            } catch (Exception e) {
                Slog.e(TAG, "StopServiceToken: Error stopping service token", e);
                return true;
            }
        }
    }

    @ProxyMethod("setActivityLocusContext")
    public static class SetActivityLocusContext extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                                        
                        if (args != null && args.length >= 2) {
                            String targetPackage = (String) args[1];
                            String currentPackage = BActivityThread.getAppPackageName();

                            
                            if (targetPackage != null && !targetPackage.equals(currentPackage)) {
                                Slog.w(TAG, "SetActivityLocusContext: Attempting to set locus context for different package: " +
                                        targetPackage + " (current: " + currentPackage + "), returning success");
                                return null; 
                            }
                        }
                
                
                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetActivityLocusContext: SecurityException caught, returning success", e);
                return null; 
            } catch (Exception e) {
                Slog.e(TAG, "SetActivityLocusContext: Error setting locus context", e);
                return null; 
            }
        }
    }

    public static Object BindServiceCommon(Object who, Method method, Object[] args,int callingPackageIndex) throws Throwable {
        boolean registration = false;
        NotificationChecks.Registration attempt = null;
        boolean tracked = false, committed = false, fresh = false;
        IBinder original = null;
        ServiceConnectionDelegate scoped = null;
        int profile = -1;
        try {
            Intent intent = (Intent) args[2];
            String resolvedType = (String) args[3];
            IServiceConnection connection = (IServiceConnection) args[4];

            
            if (intent == null) {
                Slog.w(TAG, "BindServiceCommon: Intent is null, proceeding with original call");
                return method.invoke(who, args);
            }

            

            registration = registrationRequest(intent);
            if (registration) attempt = NotificationChecks.Registration.begin(intent.getAction());
            else if (NotificationChecks.knownRegistrationAction(intent.getAction()))
                NotificationChecks.Registration.request(intent.getAction(), "bind");
            if (registration) NotificationChecks.client(Client.registration_bind);
            // 1.3.81: registration request field categories
            // (enum only). The original calling-package
            // argument is classified here, before it is
            // rewritten to the host package below; the sender
            // value is never read.
            if (registration) {
                android.os.Bundle extras = intent.getExtras();
                Object caller = callingPackageIndex >= 0 && callingPackageIndex < args.length
                        ? args[callingPackageIndex] : null;
                NotificationChecks.probeRegistrationRequest(
                        extras == null ? null : extras.keySet(),
                        extras == null ? null : extras.getString("package"),
                        intent.getPackage(),
                        caller instanceof String ? (String) caller : null,
                        BlackBoxCore.getHostPkg());
                // 1.3.84: identity-view categories for this
                // registration attempt (real Binder UID of this
                // process vs guest calling BUid vs host UID).
                NotificationChecks.probeIdentityBinder(
                        android.os.Process.myUid(),
                        BActivityThread.getCallingBUid(),
                        BlackBoxCore.getHostUid());
            }
            int userId = intent.getIntExtra("_B_|_UserId", -1);
            userId = userId == -1 ? BActivityThread.getUserId() : userId;
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, userId);
            if (registration) NotificationChecks.client(resolveInfo != null && resolveInfo.serviceInfo != null
                    ? Client.registration_resolved : Client.registration_unresolved);
            // 1.3.78: checkin/MCS/GSF bind category (enum only), recorded
            // before the bloat filter so a blocked target is visible too.
            if (resolveInfo != null && resolveInfo.serviceInfo != null)
                NotificationChecks.probeGmsService(resolveInfo.serviceInfo.packageName,
                        resolveInfo.serviceInfo.name, intent.getAction(), false, false);
            if (resolveInfo != null && resolveInfo.serviceInfo != null
                    && top.niunaijun.blackbox.core.GmsCore.isBlockedGmsBloatService(
                            resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.name)) {
                NotificationChecks.probeGmsService(resolveInfo.serviceInfo.packageName,
                        resolveInfo.serviceInfo.name, intent.getAction(), false, true);
                if (registration) NotificationChecks.client(Client.registration_filtered);
                Slog.d(TAG, "Skipping bind to non-essential GMS service: " + resolveInfo.serviceInfo.name);
                return 0;
            }
            tracked = registration && connection != null &&
                    "com.facebook.aura".equals(BActivityThread.getAppPackageName()) &&
                    resolveInfo != null && resolveInfo.serviceInfo != null &&
                    "com.google.android.gms".equals(resolveInfo.serviceInfo.packageName);
            if (tracked) {
                original = connection.asBinder();
                fresh = ServiceConnectionDelegate.getDelegate(original) == null;
                profile = userId;
                intent = new Intent(intent);
            }
            if (resolveInfo != null || AppSystemEnv.isOpenPackage(intent.getComponent())) {
                Intent proxyIntent = BlackBoxCore.getBActivityManager().bindService(intent,
                        connection == null ? null : connection.asBinder(),
                        resolvedType,
                        userId);
                if (tracked && (proxyIntent == null || proxyIntent.getComponent() == null ||
                        !BlackBoxCore.getHostPkg().equals(proxyIntent.getComponent().getPackageName()))) {
                    NotificationChecks.client(Client.registration_route_missing);
                    return 0;
                }
                // 1.3.63 reliable lease trigger. The server bindService
                // call above has returned, so its ActiveServices lock is
                // released and startProcessLocked has already run; this
                // binder call cannot deadlock against that lock, and the
                // keeper only schedules async work. Failure here must
                // never break the guest bind. 1.3.64: record the call and
                // the wrapper outcome in the guest PUSH ring (enum only),
                // so a trigger that never reaches the server is visible
                // even if server history churns.
                if (tracked) {
                    NotificationChecks.client(Client.reg_client_trigger_call);
                    int trigger = BlackBoxCore.getBActivityManager().onRegistrationBind(userId,
                            resolveInfo.serviceInfo.processName);
                    NotificationChecks.client(trigger == 0 ? Client.reg_client_trigger_ok
                            : trigger == 1 ? Client.reg_client_trigger_service_null
                            : trigger == 2 ? Client.reg_client_trigger_remote_exception
                            : Client.reg_client_trigger_runtime_exception);
                }
                if (connection != null) {
                    if (intent.getComponent() == null && resolveInfo != null) {
                        intent.setComponent(new ComponentName(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.name));
                    }
                    ServiceConnectionDelegate proxy = ServiceConnectionDelegate.createProxy(connection, intent, tracked);
                    if (tracked) {
                        scoped = proxy;
                        proxy.track(attempt);
                        // 1.3.68: rebind during the delayed-unbind
                        // window cancels the pending release; the
                        // original bind simply stays open, so
                        // ActiveServices and the real AMS connection
                        // records never saw an unbind at all.
                        if (proxy.cancelDelayedUnbind())
                            NotificationChecks.client(Client.reg_unbind_rebind_cancelled);
                    }
                    args[4] = proxy;

                    // ActiveServices is keyed by the original connection. Keep that same key for unbind.
                    WeakReference<?> weakReference = tracked ? null : BRLoadedApkServiceDispatcherInnerConnection.get(connection).mDispatcher();
                    if (weakReference != null) {
                        BRLoadedApkServiceDispatcher.get(weakReference.get())._set_mConnection(proxy);
                    }
                }

                
                if (proxyIntent != null && proxyIntent.getComponent() != null && 
                    proxyIntent.getComponent().getPackageName().equals(BlackBoxCore.getHostPkg())){
                    int flagsIndex = getFlagsIndex(args);
                    if (flagsIndex >= 0) {
                        if (tracked && args[flagsIndex] instanceof Long) {
                            args[flagsIndex] = (Long)args[flagsIndex] & ~((long)Context.BIND_EXTERNAL_SERVICE & 0xffffffffL);
                        } else {
                            args[flagsIndex] = MethodParameterUtils.toInt(args[flagsIndex]) & ~Context.BIND_EXTERNAL_SERVICE;
                        }
                    }
                }
                args[callingPackageIndex] = BlackBoxCore.getHostPkg();

                if (proxyIntent != null) {
                    args[2] = proxyIntent;
                }
            }
            Object result = method.invoke(who, args);
            committed = result instanceof Number && ((Number)result).intValue() > 0;
            if (attempt != null && committed) attempt.note(NotificationChecks.Registration.Step.accepted);
            if (registration) NotificationChecks.registrationResult(result);
            if (committed && fresh && scoped != null) scoped.watchRegistration();
            return result;
        } catch (Exception e) {
            if (attempt != null) {
                attempt.note(NotificationChecks.Registration.Step.failed);
                attempt = null;
            }
            if (registration) NotificationChecks.client(Client.registration_bind_error);
            if (tracked) {
                if (e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null)
                    throw e.getCause();
                throw e;
            }
            Slog.e(TAG, "BindServiceCommon: Unexpected error", e);
            return method.invoke(who, args);
        } finally {
            if (attempt != null && !committed) attempt.note(NotificationChecks.Registration.Step.refused);
            if (tracked && fresh && !committed) {
                if (scoped != null) scoped.releaseRegistration(false);
                try { BlackBoxCore.getBActivityManager().unbindService(original, profile); }
                catch (RuntimeException ignored) {}
            }
        }
    }

    private static int getFlagsIndex(Object[] args) {
        
        for (int i = 5; i < args.length; i++) {
            Object arg = args[i];
            if (arg instanceof Integer || arg instanceof Long) {
                return i;
            }
        }
        return -1;
    }
    @ProxyMethod("bindService")
    public static class BindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,6);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindServiceInstance")
    public static class bindServiceInstance extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    
    @ProxyMethod("bindIsolatedService")
    public static class BindIsolatedService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            args[6] = null;
            return BindServiceCommon(who,method,args,7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    @ProxyMethod("unbindService")
    public static class UnbindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IServiceConnection iServiceConnection = (IServiceConnection) args[0];
            if (iServiceConnection == null) {
                return method.invoke(who, args);
            }
            ServiceConnectionDelegate releasing = ServiceConnectionDelegate.getDelegate(iServiceConnection.asBinder());
            if (releasing != null) releasing.traceReleaseRequest();
            // 1.3.68: delay the real unbind of a tracked registration
            // connection by 90s (see ServiceConnectionDelegate). The
            // guest sees success now; neither the server
            // ActiveServices record nor the real AMS binding is torn
            // down until the timer fires, so the GMS registration
            // service stays bound and its process gets no last-unbind
            // cleanup trigger. Repeat unbinds reset the timer.
            if (releasing != null && releasing.isRegistration()) {
                final Object[] unbindArgs = args.clone();
                final int userId = BActivityThread.getUserId();
                final IBinder originalBinder = iServiceConnection.asBinder();
                final ServiceConnectionDelegate delegate = releasing;
                int delayed = delegate.delayUnbind(() -> {
                    BlackBoxCore.getBActivityManager().unbindService(originalBinder, userId);
                    unbindArgs[0] = delegate;
                    try { method.invoke(who, unbindArgs); }
                    catch (Exception e) { throw new RuntimeException(e); }
                    delegate.releaseRegistration();
                });
                if (delayed >= 0) {
                    NotificationChecks.client(delayed == 1
                            ? Client.reg_unbind_extended : Client.reg_unbind_delayed);
                    // unbindService returns boolean on current
                    // Android; report success to the guest now.
                    return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
                }
            }
            BlackBoxCore.getBActivityManager().unbindService(iServiceConnection.asBinder(), BActivityThread.getUserId());
            ServiceConnectionDelegate delegate = ServiceConnectionDelegate.getDelegate(iServiceConnection.asBinder());
            if (delegate != null) {
                args[0] = delegate;
            }
            Object result = method.invoke(who, args);
            if (delegate != null) delegate.releaseRegistration();
            return result;
        }
    }

    @ProxyMethod("getRunningAppProcesses")
    public static class GetRunningAppProcesses extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningAppProcessInfo runningAppProcesses = BActivityManager.get().getRunningAppProcesses(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningAppProcesses == null) {
                return new ArrayList<>();
            }
            return runningAppProcesses.mAppProcessInfoList;
        }
    }

    @ProxyMethod("getServices")
    public static class GetServices extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningServiceInfo runningServices = BActivityManager.get().getRunningServices(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningServices == null) {
                return new ArrayList<>();
            }
            return runningServices.mRunningServiceInfoList;
        }
    }

    @ProxyMethod("getIntentSender")
    public static class GetIntentSender extends MethodHook {
        private static final int INTENT_SENDER_FOREGROUND_SERVICE = 5;

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int type = (int) args[0];
            Intent[] intents = (Intent[]) args[getIntentsIndex(args)];
            MethodParameterUtils.replaceFirstAppPkg(args);

            if (intents != null) {
                for (int i = 0; i < intents.length; i++) {
                    Intent intent = intents[i];
                    if (intent == null) {
                        continue;
                    }
                    // 1.3.95: creation-time target category for
                    // guest GMS/GSF PendingIntents; the original
                    // intent is visible here, unlike forward-time
                    // reflection. Categories only.
                    String caller95 = BActivityThread.getAppPackageName();
                    if ("com.google.android.gms".equals(caller95)
                            || "com.google.android.gsf".equals(caller95)) {
                        NotificationChecks.probePendingIntentCreate(type,
                                intent.getAction(),
                                intent.getComponent() == null ? null
                                        : intent.getComponent().getClassName());
                    }
                    switch (type) {
                        case ActivityManagerCompat.INTENT_SENDER_ACTIVITY: {
                            Intent shadow = new Intent();
                            shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyPendingActivity(BActivityThread.getAppPid())));
                            if (intent.getAction() != null) {
                                shadow.setAction(intent.getAction());
                            }
                            if (intent.getData() != null) {
                                shadow.setData(intent.getData());
                            }
                            ProxyPendingRecord.saveStub(shadow, intent, BActivityThread.getUserId());
                            intents[i] = shadow;
                            break;
                        }
                        case ActivityManagerCompat.INTENT_SENDER_SERVICE:
                        case INTENT_SENDER_FOREGROUND_SERVICE: {
                            Intent shadow = new Intent();
                            shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyService(BActivityThread.getAppPid())));
                            if (intent.getAction() != null) {
                                shadow.setAction(intent.getAction());
                            }
                            if (intent.getData() != null) {
                                shadow.setData(intent.getData());
                            }
                            ProxyPendingRecord.saveStub(shadow, intent, BActivityThread.getUserId());
                            intents[i] = shadow;
                            if (type == INTENT_SENDER_FOREGROUND_SERVICE) {
                                args[0] = ActivityManagerCompat.INTENT_SENDER_SERVICE;
                            }
                            break;
                        }
                        case ActivityManagerCompat.INTENT_SENDER_BROADCAST: {
                            Intent shadow = new Intent();
                            shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), top.niunaijun.blackbox.proxy.ProxyBroadcastReceiver.class.getName()));
                            if (intent.getAction() != null) {
                                shadow.setAction(intent.getAction());
                            }
                            if (intent.getData() != null) {
                                shadow.setData(intent.getData());
                            }
                            ProxyBroadcastRecord.saveStub(shadow, intent, BActivityThread.getUserId());
                            intents[i] = shadow;
                            break;
                        }
                    }
                }
            }
            IInterface invoke = (IInterface) method.invoke(who, args);
            if (invoke != null) {
                String[] packagesForUid = BPackageManager.get().getPackagesForUid(BActivityThread.getCallingBUid());
                if (packagesForUid.length < 1) {
                    packagesForUid = new String[]{BlackBoxCore.getHostPkg()};
                }
                BlackBoxCore.getBActivityManager().getIntentSender(invoke.asBinder(), packagesForUid[0], BActivityThread.getCallingBUid());
            }
            return invoke;
        }

        private int getIntentsIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof Intent[]) {
                    return i;
                }
            }
            if (BuildCompat.isR()) {
                return 6;
            } else {
                return 5;
            }
        }
    }

    @ProxyMethod("getPackageForIntentSender")
    public static class getPackageForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            String creatorPkg = BlackBoxCore.getBActivityManager()
                    .getPackageForIntentSender(invoke.asBinder());
            // 1.3.84: creator package category as GMS sees it.
            NotificationChecks.probeIdentityCreatorPkg(creatorPkg,
                    BlackBoxCore.getHostPkg());
            return creatorPkg;
        }
    }

    @ProxyMethod("getUidForIntentSender")
    public static class getUidForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            int creatorUid = BlackBoxCore.getBActivityManager()
                    .getUidForIntentSender(invoke.asBinder());
            // 1.3.84: creator UID category as GMS sees it.
            NotificationChecks.probeIdentityCreatorUid(creatorUid,
                    BlackBoxCore.getHostUid());
            return creatorUid;
        }
    }

    @ProxyMethod("getIntentSenderWithSourceToken")
    public static class GetIntentSenderWithSourceToken extends GetIntentSender {
    }

    @ProxyMethod("getIntentSenderWithFeature")
    public static class GetIntentSenderWithFeature extends GetIntentSender {
    }

    @ProxyMethod("broadcastIntentWithFeature")
    public static class BroadcastIntentWithFeature extends BroadcastIntent {
    }

    @ProxyMethod("broadcastIntent")
    public static class BroadcastIntent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int intentIndex = getIntentIndex(args);
            Intent intent = (Intent) args[intentIndex];
            String resolvedType = (String) args[intentIndex + 1];
            boolean registration = registrationRequest(intent);
            if (registration) NotificationChecks.client(Client.registration_broadcast);
            if (intent != null && (registration || NotificationChecks.knownRegistrationAction(intent.getAction())))
                NotificationChecks.Registration.request(intent.getAction(), "broadcast");
            if (intent != null) NotificationChecks.Registration.outgoing(intent.getAction(),
                    intent.getComponent() == null ? intent.getPackage() : intent.getComponent().getPackageName(),false);
            // 1.3.80: checkin/MCS broadcast send category (enum only).
            if (intent != null) NotificationChecks.probeCheckinBroadcast(intent.getAction());
            NotificationChecks.probeMcsConnection(intent);
            Intent proxyIntent = BlackBoxCore.getBActivityManager().sendBroadcast(intent, resolvedType, BActivityThread.getUserId());
            if (proxyIntent != null) {
                proxyIntent.setExtrasClassLoader(BActivityThread.getApplication().getClassLoader());
                ProxyBroadcastRecord.saveStub(proxyIntent, intent, BActivityThread.getUserId());
                args[intentIndex] = proxyIntent;
            }
            
            for (int i = 0; i < args.length; i++) {
                Object o = args[i];
                if (o instanceof String[]) {
                    args[i] = null;
                }
            }
            return method.invoke(who, args);
        }

        int getIntentIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof Intent) {
                    return i;
                }
            }
            return 1;
        }
    }

    @ProxyMethod("unregisterReceiver")
    public static class unregisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args != null && args.length > 0 && args[0] instanceof IIntentReceiver) {
                InnerReceiverDelegate.removeDelegate((IIntentReceiver) args[0]);
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("finishReceiver")
    public static class finishReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args != null && args.length > 0 && args[0] instanceof IBinder) {
                InnerReceiverDelegate delegate = InnerReceiverDelegate.getDelegate((IBinder) args[0]);
                if (delegate != null) {
                    args[0] = delegate.asBinder();
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("publishService")
    public static class PublishService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("peekService")
    public static class PeekService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastAppPkg(args);
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            IBinder peek = BlackBoxCore.getBActivityManager().peekService(intent, resolvedType, BActivityThread.getUserId());
            return peek;
        }
    }

    
    @ProxyMethod("sendIntentSender")
    public static class SendIntentSender extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    
    @ProxyMethod("registerReceiverWithFeature")
    public static class RegisterReceiverWithFeature extends MethodHook{
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = getReceiverIndex();
            IntentFilter filter = findIntentFilter(args);
            // On Android 14+ (API 34+), ActivityThread.scheduleRegisteredReceiver() requires the
            // real LoadedApk.ReceiverDispatcher.InnerReceiver to finish broadcast delivery; wrapping
            // system broadcasts (SCREEN_ON, SCREEN_OFF, CLOSE_SYSTEM_DIALOGS, etc.) in
            // InnerReceiverDelegate triggers a 10s BROADCAST OF INTENT ANR.
            if (args[receiverIndex] != null && !isSystemOnlyFilter(filter)) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }
            
            if (args[getPermissionIndex()] != null) {
                args[getPermissionIndex()] = null;
            }

            if (BuildCompat.isU()) {
                int flagsIndex = args.length - 1;
                int flags = (int)args[flagsIndex];
                if((flags & RECEIVER_NOT_EXPORTED) == 0 && (flags & RECEIVER_EXPORTED) == 0){
                    flags |= RECEIVER_NOT_EXPORTED;
                }
                args[flagsIndex] = flags;
            }

            return method.invoke(who, args);
        }

        private static IntentFilter findIntentFilter(Object[] args) {
            if (args == null) return null;
            for (Object arg : args) {
                if (arg instanceof IntentFilter) {
                    return (IntentFilter) arg;
                }
            }
            return null;
        }

        private static boolean isSystemOnlyFilter(IntentFilter filter) {
            if (filter == null) return false;
            int count = filter.countActions();
            if (count <= 0) return false;
            for (int i = 0; i < count; i++) {
                String action = filter.getAction(i);
                if (action == null) return false;
                if (!action.startsWith("android.")
                        && !action.startsWith("com.android.")
                        && !action.startsWith("com.samsung.")
                        && !action.startsWith("com.sec.")) {
                    return false;
                }
            }
            return true;
        }

        public int getReceiverIndex() {
            if (BuildCompat.isS()) {
                return 4;
            }
            return 3;
        }

        public int getPermissionIndex() {
            if (BuildCompat.isS()) {
                return 6;
            }
            return 5;
        }
    }

    
    @ProxyMethod("registerReceiver")
    public static class RegisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = 2;
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }
            int permissionIndex = 4;
            
            if (args[permissionIndex] != null) {
                args[permissionIndex] = null;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("grantUriPermission")
    public static class GrantUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setServiceForeground")
    public static class setServiceForeground extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            
            for (int i = args.length - 1; i >= 0; i--) {
                if (args[i] instanceof Integer) {
                    args[i] = 0; 
                    break;
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getHistoricalProcessExitReasons")
    public static class getHistoricalProcessExitReasons extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
    }

    @ProxyMethod("getCurrentUser")
    public static class getCurrentUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("checkPermissionForDevice")
    public static class checkPermissionForDevice extends checkPermission {
    }

    @ProxyMethod("checkPermissionWithToken")
    public static class checkPermissionWithToken extends checkPermission {
    }

    @ProxyMethod("checkPermission")
    public static class checkPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstUid(args);
            MethodParameterUtils.replaceLastUid(args);
            String permission = (args != null && args.length > 0 && args[0] instanceof String) ? (String) args[0] : null;
            if (permission != null && (permission.equals(Manifest.permission.ACCOUNT_MANAGER)
                    || permission.equals(Manifest.permission.SEND_SMS))) {
                return PackageManager.PERMISSION_GRANTED;
            }
            
            
            if (isAudioPermission(permission)) {
                Slog.d(TAG, "ActivityManager " + method.getName() + ": Granting audio permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }

            
            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "ActivityManager " + method.getName() + ": Granting storage/media permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }
            
            return method.invoke(who, args);
        }
    }

    
    private static boolean isAudioPermission(String permission) {
        if (permission == null) return false;
        return permission.equals(Manifest.permission.RECORD_AUDIO)
                || permission.equals(Manifest.permission.CAPTURE_AUDIO_OUTPUT)
                || permission.equals(Manifest.permission.MODIFY_AUDIO_SETTINGS)
                || permission.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CAMERA")
                || permission.equals("android.permission.FOREGROUND_SERVICE_LOCATION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_HEALTH")
                || permission.equals("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED")
                || permission.equals("android.permission.FOREGROUND_SERVICE_PHONE_CALL")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE");
    }

    @ProxyMethod("checkUriPermission")
    public static class checkUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return PERMISSION_GRANTED;
        }
    }

    
    private static boolean isStorageOrMediaPermission(String permission) {
        if (permission == null) return false;
        if (permission.equals(Manifest.permission.READ_EXTERNAL_STORAGE)
                || permission.equals(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return true;
        }
        if (permission.equals(Manifest.permission.READ_MEDIA_AUDIO)
                || permission.equals(Manifest.permission.READ_MEDIA_VIDEO)
                || permission.equals(Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals("android.permission.READ_MEDIA_VISUAL")
                || permission.equals("android.permission.READ_MEDIA_AURAL")
                || permission.equals(Manifest.permission.ACCESS_MEDIA_LOCATION)) {
            return true;
        }
        if (permission.equals("android.permission.READ_MEDIA_AUDIO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VIDEO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_IMAGES_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_AURAL_USER_SELECTED")) {
                return true;
        }
        return false;
    }

    
    @ProxyMethod("setTaskDescription")
    public static class SetTaskDescription extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ActivityManager.TaskDescription td = (ActivityManager.TaskDescription) args[1];
            args[1] = TaskDescriptionCompat.fix(td);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setRequestedOrientation")
    public static class setRequestedOrientation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (Throwable e) {
                e.printStackTrace();
            }
            return 0;
        }
    }

    @ProxyMethod("registerUidObserver")
    public static class registerUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("unregisterUidObserver")
    public static class unregisterUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("updateConfiguration")
    public static class updateConfiguration extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    // 1.3.67: guest kill/restart calls. On device the GMS registration
    // slot died by SIGKILL ~100ms after bind even as a visible
    // foreground service, which the system cached killer does not do;
    // an explicit kill is suspected. These IActivityManager methods
    // previously had no hook, so a guest call passed through to the
    // real AMS with the host calling package and could kill host slot
    // processes. Record method/target/caller categories (enum only,
    // guest PUSH ring) and swallow calls that target GMS or cannot be
    // scoped away from the host slots. Other targets keep the
    // original pass-through behaviour.
    // Blind spot: Process.killProcess(int) is a static call inside
    // the guest process and cannot be intercepted at this binder
    // proxy; if no kill probe appears and the slot still dies, that
    // (or a native signal) is the remaining explanation.
    public static class KillCall extends MethodHook {
        private final Client methodEvent;
        private final boolean packageTarget;

        KillCall(Client methodEvent, boolean packageTarget) {
            this.methodEvent = methodEvent;
            this.packageTarget = packageTarget;
        }

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String caller = null;
            try {
                caller = BActivityThread.getAppPackageName();
            } catch (RuntimeException | LinkageError ignored) {
            }
            String target = null;
            if (packageTarget && args != null) {
                for (Object arg : args) {
                    if (arg instanceof String) {
                        target = (String) arg;
                        break;
                    }
                }
            }
            boolean callerGms = "com.google.android.gms".equals(caller);
            boolean targetGms = target != null && (target.equals("com.google.android.gms")
                    || target.startsWith("com.google.android.gms:")
                    || target.startsWith("com.google.android.gms."));
            // Package-scoped calls are swallowed only for GMS targets.
            // Uid/pid/process-group/all-background calls cannot be
            // scoped to a guest package here: every guest slot shares
            // the host uid, so passing one through risks killing host
            // slots (including the registration process under lease).
            // A guest has no legitimate need to kill by uid/pid, so
            // those are swallowed for any guest caller.
            boolean swallow = packageTarget ? targetGms : true;
            NotificationChecks.client(methodEvent);
            NotificationChecks.client(target == null ? Client.gms_kill_target_unknown
                    : targetGms ? Client.gms_kill_target_gms
                    : "com.facebook.aura".equals(target) ? Client.gms_kill_target_muse
                    : Client.gms_kill_target_other);
            NotificationChecks.client(callerGms ? Client.gms_kill_caller_gms
                    : "com.facebook.aura".equals(caller) ? Client.gms_kill_caller_muse
                    : Client.gms_kill_caller_other);
            NotificationChecks.client(swallow ? Client.gms_kill_swallowed
                    : Client.gms_kill_passed);
            if (swallow) {
                // Success semantics: void methods return null,
                // killPids returns boolean.
                return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("killBackgroundProcesses")
    public static class killBackgroundProcesses extends KillCall {
        public killBackgroundProcesses() {
            super(Client.gms_kill_bg_processes, true);
        }
    }

    @ProxyMethod("restartPackage")
    public static class restartPackage extends KillCall {
        public restartPackage() {
            super(Client.gms_kill_restart_package, true);
        }
    }

    @ProxyMethod("forceStopPackage")
    public static class forceStopPackage extends KillCall {
        public forceStopPackage() {
            super(Client.gms_kill_force_stop, true);
        }
    }

    @ProxyMethod("forceStopPackageAsUser")
    public static class forceStopPackageAsUser extends KillCall {
        public forceStopPackageAsUser() {
            super(Client.gms_kill_force_stop, true);
        }
    }

    @ProxyMethod("killPackageProcesses")
    public static class killPackageProcesses extends KillCall {
        public killPackageProcesses() {
            super(Client.gms_kill_package_processes, true);
        }
    }

    @ProxyMethod("killApplicationProcess")
    public static class killApplicationProcess extends KillCall {
        public killApplicationProcess() {
            // First String arg is the process name.
            super(Client.gms_kill_app_process, true);
        }
    }

    @ProxyMethod("killApplicationWithSystemException")
    public static class killApplicationWithSystemException extends KillCall {
        public killApplicationWithSystemException() {
            // First String arg is the process name.
            super(Client.gms_kill_app_system_exception, true);
        }
    }

    @ProxyMethod("killUid")
    public static class killUid extends KillCall {
        public killUid() {
            super(Client.gms_kill_uid, false);
        }
    }

    @ProxyMethod("killPids")
    public static class killPids extends KillCall {
        public killPids() {
            super(Client.gms_kill_pids, false);
        }
    }

    @ProxyMethod("killProcessGroup")
    public static class killProcessGroup extends KillCall {
        public killProcessGroup() {
            super(Client.gms_kill_process_group, false);
        }
    }

    @ProxyMethod("killAllBackgroundProcesses")
    public static class killAllBackgroundProcesses extends KillCall {
        public killAllBackgroundProcesses() {
            super(Client.gms_kill_all_bg, false);
        }
    }

    @ProxyMethod("killProcessesBelowForeground")
    public static class killProcessesBelowForeground extends KillCall {
        public killProcessesBelowForeground() {
            // First String arg is a reason, not a package.
            super(Client.gms_kill_below_fg, false);
        }
    }
}
