package top.niunaijun.blackbox.app.dispatcher;

import top.niunaijun.blackbox.core.system.notification.NotificationChecks;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.ServiceRecord;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.proxy.record.ProxyServiceRecord;

import static android.app.Service.START_NOT_STICKY;



public class AppServiceDispatcher {
    public static final String TAG = "AppServiceDispatcher";

    private static final AppServiceDispatcher sServiceDispatcher = new AppServiceDispatcher();

    private Map<Intent.FilterComparison, ServiceRecord> mService = new HashMap<>();
    private final Map<ServiceRecord, Runnable> mRegistrationGrace = new HashMap<>();
    private static final long REGISTRATION_GRACE_MS = 60_000L;

    public static AppServiceDispatcher get() {
        return sServiceDispatcher;
    }

    private final Handler mHandler = BlackBoxCore.get().getHandler();

    public IBinder onBind(Intent proxyIntent) {
        ProxyServiceRecord serviceRecord = ProxyServiceRecord.create(proxyIntent);
        Intent intent = serviceRecord.mServiceIntent;
        ServiceInfo serviceInfo = serviceRecord.mServiceInfo;

        if (intent == null || serviceInfo == null)
            return null;



        boolean provider = NotificationChecks.registration(intent.getAction(), serviceInfo.packageName);
        if (provider) NotificationChecks.client(NotificationChecks.Client.gms_bind_enter);
        // 1.3.72: .71 flipped the self name here, before service
        // creation, and the app ANR'd on device immediately. Creating
        // the GMS service while this slot already reports the main
        // process name can send chimera down its main-process init
        // path on the slot main thread. The flip now happens only
        // after the service binder exists (see return points below),
        // so creation/onBind run under the :persistent identity that
        // .70 proved stable, and only the registration request that
        // arrives afterwards sees the main name.
        boolean push = NotificationChecks.isPush(intent.getAction());
        if (push) NotificationChecks.client(NotificationChecks.Client.push_bind);
        boolean accepted = false, returnedNull = false;
        // Observe elapsed time only. No second bind or main-thread timeout.
        long setup = provider ? android.os.SystemClock.elapsedRealtime() : 0L;
        try {
            Service service = getOrCreateService(serviceRecord);
            if (provider && android.os.SystemClock.elapsedRealtime() - setup >= 5000L)
                NotificationChecks.client(NotificationChecks.Client.gms_bind_setup_slow);
            if (service == null)
                return null;
            intent.setExtrasClassLoader(service.getClassLoader());

            ServiceRecord record = findRecord(intent);
            if (provider && cancelRegistrationGrace(record, null))
                NotificationChecks.client(NotificationChecks.Client.gms_grace_rebind);

            record.incrementAndGetBindCount(intent);
            if (record.hasBinder(intent)) {
                if (record.isRebind()) {
                    service.onRebind(intent);
                    record.setRebind(false);
                }
                if (provider) NotificationChecks.client(NotificationChecks.Client.gms_bind_cached);
                IBinder cached = record.getBinder(intent);
                accepted = cached != null;
                if (provider) flipSelfNameForRegistration();
                return provider ? wrapRegistrationBinder(cached) : cached;
            }

            try {
                if (provider) NotificationChecks.client(NotificationChecks.Client.gms_bind_service);
                IBinder iBinder;
                long call = provider ? android.os.SystemClock.elapsedRealtime() : 0L;
                try {
                    iBinder = service.onBind(intent);
                } finally {
                    if (provider && android.os.SystemClock.elapsedRealtime() - call >= 5000L)
                        NotificationChecks.client(NotificationChecks.Client.gms_bind_call_slow);
                }
                returnedNull = iBinder == null;
                if (!returnedNull) record.addBinder(intent, iBinder);
                accepted = iBinder != null;
                if (provider && accepted) flipSelfNameForRegistration();
                return provider ? wrapRegistrationBinder(iBinder) : iBinder;
            } catch (Throwable e) {
                if (!push && !provider) e.printStackTrace();
            }
            return null;
        } finally {
            if (provider) NotificationChecks.client(accepted ? NotificationChecks.Client.gms_bind_ready :
                    returnedNull ? NotificationChecks.Client.gms_bind_null : NotificationChecks.Client.gms_bind_failed);
            if (push) NotificationChecks.client(accepted ? NotificationChecks.Client.push_bound :
                    NotificationChecks.Client.push_bind_failed);
        }
    }

    public int onStartCommand(Intent proxyIntent, int flags, int startId) {
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            return START_NOT_STICKY;
        }


        Service service = getOrCreateService(stubRecord);
        if (service == null)
            return START_NOT_STICKY;
        stubRecord.mServiceIntent.setExtrasClassLoader(service.getClassLoader());
        ServiceRecord record = findRecord(stubRecord.mServiceIntent);
        cancelRegistrationGrace(record, NotificationChecks.Client.gms_grace_cancel_start);
        record.setStartId(stubRecord.mStartId);

        try {
            NotificationChecks.reply(stubRecord.mServiceIntent);
            NotificationChecks.delivery(stubRecord.mServiceIntent.getAction(),true);
            int i = service.onStartCommand(stubRecord.mServiceIntent, flags, stubRecord.mStartId);
            BlackBoxCore.getBActivityManager().onStartCommand(proxyIntent, stubRecord.mUserId);
            return i;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return START_NOT_STICKY;
    }

    public void onDestroy() {
        if (mService.size() > 0) {
            for (ServiceRecord record : new java.util.ArrayList<>(mService.values())) {
                if (mRegistrationGrace.containsKey(record)) continue;
                try {
                    record.getService().onDestroy();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        java.util.Iterator<Map.Entry<Intent.FilterComparison, ServiceRecord>> records = mService.entrySet().iterator();
        while (records.hasNext()) {
            if (!mRegistrationGrace.containsKey(records.next().getValue())) records.remove();
        }

    }

    public void onConfigurationChanged(Configuration newConfig) {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onConfigurationChanged(newConfig);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }

    }

    public void onLowMemory() {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onLowMemory();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }

    }

    public void onTrimMemory(int level) {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onTrimMemory(level);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        
    }

    public boolean onUnbind(Intent proxyIntent) {
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            return false;
        }
        Intent intent = stubRecord.mServiceIntent;

        boolean trackRelease = false;
        long releaseStarted = 0L;
        try {
            UnbindRecord unbindRecord = BlackBoxCore.getBActivityManager().onServiceUnbind(proxyIntent, BlackBoxCore.getUserId());
            if (unbindRecord == null)
                return false;

            // Distinct proxy actions can share one guest binder. A start ID
            // of zero only says "bound-only", not "last connection".
            ServiceRecord record = findRecord(intent);
            if (record == null || record.getService() == null) return false;
            boolean last = record.decreaseConnectionCount(intent);
            boolean registration = NotificationChecks.registration(intent.getAction(), stubRecord.mServiceInfo.packageName);
            if (registration)
                NotificationChecks.client(last ? NotificationChecks.Client.gms_bind_last :
                        NotificationChecks.Client.gms_bind_shared);
            if (!last) return false;

            // Trace the provider teardown separately from registration and
            // process exit. A disconnected client does not prove delivery.
            trackRelease = registration;
            if (trackRelease) releaseStarted = android.os.SystemClock.elapsedRealtime();
            Service service = record.getService();
            intent.setExtrasClassLoader(service.getClassLoader());
            if (registration && unbindRecord.getStartId() == 0 && record.getStartId() == 0) {
                // Defer onUnbind too: GMS may tear down pending registration
                // work there, before its async reply. Grace expiry runs it.
                scheduleRegistrationGrace(record, intent, proxyIntent);
                return false;
            }
            boolean rebind = service.onUnbind(intent);
            if (trackRelease) NotificationChecks.client(NotificationChecks.Client.gms_bind_unbound);
            if (unbindRecord.getStartId() == 0) {
                mService.remove(new Intent.FilterComparison(intent));
                if (trackRelease) NotificationChecks.client(NotificationChecks.Client.gms_bind_destroying);
                service.onDestroy();
                if (trackRelease) NotificationChecks.client(NotificationChecks.Client.gms_bind_destroyed);
                BlackBoxCore.getBActivityManager().onServiceDestroy(proxyIntent, BlackBoxCore.getUserId());
                if (trackRelease) NotificationChecks.client(NotificationChecks.Client.gms_bind_detached);
            } else {
                record.setRebind(rebind);
                if (trackRelease) NotificationChecks.client(NotificationChecks.Client.gms_bind_retained);
            }
        } catch (Throwable e) {
            if (trackRelease) NotificationChecks.client(NotificationChecks.Client.gms_bind_release_failed);
            else e.printStackTrace();
        } finally {
            if (trackRelease && android.os.SystemClock.elapsedRealtime() - releaseStarted >= 5000L)
                NotificationChecks.client(NotificationChecks.Client.gms_bind_release_slow);
        }
        return false;
    }

    public IBinder peekService(Intent intent) {
        ServiceRecord record = findRecord(intent);
        if (record == null) {
            return null;
        }
        IBinder binder = record.getBinder(intent);
        synchronized (mRegistrationWrappers) {
            IBinder wrapped = mRegistrationWrappers.get(binder);
            return wrapped != null ? wrapped : binder;
        }
    }

    public void stopService(Intent intent) {
        if (intent == null)
            return;
        ServiceRecord record = findRecord(intent);
        if (record == null)
            return;
        if (record.getService() != null) {
            boolean destroy = record.getStartId() > 0;
            try {
                if (destroy) {
                    cancelRegistrationGrace(record, NotificationChecks.Client.gms_grace_cancel_stop);
                    mHandler.post(() -> record.getService().onDestroy());
                    BlackBoxCore.getBActivityManager().onServiceDestroy(intent, BlackBoxCore.getUserId());
                    mService.remove(new Intent.FilterComparison(intent));
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
        }
    }

    // Proxy service callbacks and this handler run on the main thread.
    private boolean cancelRegistrationGrace(ServiceRecord record, NotificationChecks.Client reason) {
        Runnable pending = mRegistrationGrace.remove(record);
        if (pending == null) return false;
        mHandler.removeCallbacks(pending);
        if (reason != null) NotificationChecks.client(reason);
        return true;
    }

    private void scheduleRegistrationGrace(ServiceRecord record, Intent intent, Intent proxyIntent) {
        cancelRegistrationGrace(record, NotificationChecks.Client.gms_grace_cancel_replaced);
        final int userId = BlackBoxCore.getUserId();
        Runnable pending = () -> {
            mRegistrationGrace.remove(record);
            if (findRecord(intent) != record) {
                NotificationChecks.client(NotificationChecks.Client.gms_grace_skip_record);
                return;
            }
            if (record.getStartId() != 0) {
                NotificationChecks.client(NotificationChecks.Client.gms_grace_skip_started);
                return;
            }
            if (record.hasConnections()) {
                NotificationChecks.client(NotificationChecks.Client.gms_grace_skip_connected);
                return;
            }
            mService.remove(new Intent.FilterComparison(intent));
            NotificationChecks.client(NotificationChecks.Client.gms_grace_destroy);
            try {
                record.getService().onUnbind(intent);
                record.getService().onDestroy();
            } catch (Throwable e) {
                NotificationChecks.client(NotificationChecks.Client.gms_bind_release_failed);
            } finally {
                try {
                    BlackBoxCore.getBActivityManager().onServiceDestroy(proxyIntent, userId);
                } catch (Throwable e) {
                    NotificationChecks.client(NotificationChecks.Client.gms_bind_release_failed);
                }
            }
        };
        mRegistrationGrace.put(record, pending);
        NotificationChecks.client(NotificationChecks.Client.gms_grace_enter);
        mHandler.postDelayed(pending, REGISTRATION_GRACE_MS);
    }

    private ServiceRecord findRecord(Intent intent) {
        return mService.get(new Intent.FilterComparison(intent));
    }

    private Service getOrCreateService(ProxyServiceRecord proxyServiceRecord) {
        Intent intent = proxyServiceRecord.mServiceIntent;
        ServiceInfo serviceInfo = proxyServiceRecord.mServiceInfo;
        IBinder token = proxyServiceRecord.mToken;

        ServiceRecord record = findRecord(intent);
        if (record != null && record.getService() != null) {
            return record.getService();
        }
        Service service = BlackBoxCore.currentActivityThread().createService(serviceInfo, token);
        if (service == null)
            return null;
        record = new ServiceRecord();
        record.setService(service);
        mService.put(new Intent.FilterComparison(intent), record);
        return service;
    }

    private boolean mNameFlipped;
    private String mOriginalBoundName;
    private String mOriginalCurrentName;
    private final Runnable mRestoreName = () -> {
        if (!mNameFlipped) return;
        mNameFlipped = false;
        // 1.3.72: restore the exact values found before the flip.
        // .71 hardcoded :persistent, which permanently rewrote the
        // framework current-process name (originally the host slot
        // name) even after the window closed.
        if (restoreSelfProcessName())
            NotificationChecks.client(NotificationChecks.Client.reg_name_spoof_restored);
    };

    private void flipSelfNameForRegistration() {
        if (!"com.google.android.gms:persistent".equals(BActivityThread.getAppProcessName()))
            return;
        mHandler.removeCallbacks(mRestoreName);
        if (!mNameFlipped && setSelfProcessName("com.google.android.gms")) {
            mNameFlipped = true;
            NotificationChecks.client(NotificationChecks.Client.reg_name_spoof_self);
        }
        if (mNameFlipped) mHandler.postDelayed(mRestoreName, 120_000L);
    }

    // Flip only the guest-visible views: ActivityThread bound-app
    // processName (getProcessName/Application.getProcessName paths)
    // and the static current-process name when present. Originals are
    // saved on the first flip so restore is exact.
    private boolean setSelfProcessName(String name) {
        boolean ok = false;
        try {
            Object thread = Class.forName("android.app.ActivityThread")
                    .getMethod("currentActivityThread").invoke(null);
            java.lang.reflect.Field bound = thread.getClass().getDeclaredField("mBoundApplication");
            bound.setAccessible(true);
            Object data = bound.get(thread);
            if (data != null) {
                java.lang.reflect.Field pn = data.getClass().getDeclaredField("processName");
                pn.setAccessible(true);
                if (mOriginalBoundName == null)
                    mOriginalBoundName = (String) pn.get(data);
                pn.set(data, name);
                ok = true;
            }
            try {
                java.lang.reflect.Field cur = thread.getClass().getDeclaredField("sCurrentProcessName");
                cur.setAccessible(true);
                if (mOriginalCurrentName == null)
                    mOriginalCurrentName = (String) cur.get(null);
                cur.set(null, name);
                ok = true;
            } catch (NoSuchFieldException ignored) {
            }
        } catch (Throwable ignored) {
        }
        return ok;
    }

    private boolean restoreSelfProcessName() {
        boolean ok = false;
        try {
            Object thread = Class.forName("android.app.ActivityThread")
                    .getMethod("currentActivityThread").invoke(null);
            java.lang.reflect.Field bound = thread.getClass().getDeclaredField("mBoundApplication");
            bound.setAccessible(true);
            Object data = bound.get(thread);
            if (data != null && mOriginalBoundName != null) {
                java.lang.reflect.Field pn = data.getClass().getDeclaredField("processName");
                pn.setAccessible(true);
                pn.set(data, mOriginalBoundName);
                ok = true;
            }
            try {
                java.lang.reflect.Field cur = thread.getClass().getDeclaredField("sCurrentProcessName");
                cur.setAccessible(true);
                if (mOriginalCurrentName != null) {
                    cur.set(null, mOriginalCurrentName);
                    ok = true;
                }
            } catch (NoSuchFieldException ignored) {
            }
        } catch (Throwable ignored) {
        }
        mOriginalBoundName = null;
        mOriginalCurrentName = null;
        return ok;
    }

    // 1.3.71 reply probe: wrap the registration binder handed to the
    // Muse guest. transact_in = request reached this GMS slot;
    // combined with the existing Muse-side reply observation this
    // separates "GMS never replied" from "reply lost before Muse".
    // Enum only; parcels are never read.
    private final Map<IBinder, IBinder> mRegistrationWrappers =
            new java.util.WeakHashMap<>();
    // 1.3.72: oneway forwards run on this single thread instead of
    // synchronously inside onTransact. .71 called delegate.transact
    // on the incoming binder thread; a delegate that waits on work
    // needing that thread (or the slot main thread behind it) can
    // stall the bind/registration path into an ANR. Messenger sends
    // are oneway, so copying the parcel and forwarding in order
    // preserves semantics without the synchronous re-entry.
    private final java.util.concurrent.ExecutorService mReplyForwarder =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "reg-reply-forward");
                t.setDaemon(true);
                return t;
            });

    private IBinder wrapRegistrationBinder(final IBinder delegate) {
        if (delegate == null) return null;
        synchronized (mRegistrationWrappers) {
            IBinder existing = mRegistrationWrappers.get(delegate);
            if (existing != null) return existing;
        }
        IBinder wrapper = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                NotificationChecks.client(NotificationChecks.Client.reg_reply_transact_in);
                if ((flags & IBinder.FLAG_ONEWAY) != 0 && data != null) {
                    Parcel copy = Parcel.obtain();
                    copy.appendFrom(data, 0, data.dataSize());
                    copy.setDataPosition(0);
                    mReplyForwarder.execute(() -> {
                        try {
                            delegate.transact(code, copy, null, flags);
                            NotificationChecks.client(
                                    NotificationChecks.Client.reg_reply_transact_out);
                        } catch (RemoteException | RuntimeException e) {
                            NotificationChecks.client(
                                    NotificationChecks.Client.reg_reply_transact_error);
                        } finally {
                            copy.recycle();
                        }
                    });
                    return true;
                }
                try {
                    boolean ok = delegate.transact(code, data, reply, flags);
                    NotificationChecks.client(NotificationChecks.Client.reg_reply_transact_out);
                    return ok;
                } catch (RemoteException | RuntimeException e) {
                    NotificationChecks.client(NotificationChecks.Client.reg_reply_transact_error);
                    throw e;
                }
            }



        };
        synchronized (mRegistrationWrappers) {
            mRegistrationWrappers.put(delegate, wrapper);
        }
        return wrapper;
    }
}
