package top.niunaijun.blackbox.fake.delegate;

import android.app.IBinderSession;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Intent;
import android.os.IBinder;
import android.os.RemoteException;

import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client;
import java.util.Map;

import black.android.app.BRIServiceConnectionO;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class ServiceConnectionDelegate extends IServiceConnection.Stub {
    private static final Map<IBinder, ServiceConnectionDelegate> sServiceConnectDelegate = new ConcurrentHashMap<>();
    private final IServiceConnection mConn;
    private final ComponentName mComponentName;

    private final boolean registration;
    private volatile NotificationChecks.Registration trace;
    public synchronized void track(NotificationChecks.Registration attempt) {
        if (attempt == null) return;
        if (registration && trace == null) trace = attempt;
        else attempt.note(NotificationChecks.Registration.Step.reused);
    }
    public void traceReleaseRequest() {
        if (trace != null) trace.note(NotificationChecks.Registration.Step.release_requested);
    }
    private final IBinder.DeathRecipient death = () -> {
        if (trace != null) trace.note(NotificationChecks.Registration.Step.binder_death);
        release();
    };

    private ServiceConnectionDelegate(IServiceConnection mConn, ComponentName targetComponent, boolean registration) {
        this.registration = registration;
        this.mConn = mConn;
        this.mComponentName = targetComponent;
    }

    public static ServiceConnectionDelegate getDelegate(IBinder iBinder) {
        return sServiceConnectDelegate.get(iBinder);
    }

    public static synchronized ServiceConnectionDelegate createProxy(IServiceConnection base, Intent intent, boolean registration) {
        IBinder key = base.asBinder();
        ServiceConnectionDelegate delegate = sServiceConnectDelegate.get(key);
        if (delegate != null) return delegate;
        delegate = new ServiceConnectionDelegate(base, intent.getComponent(), registration);
        sServiceConnectDelegate.put(key, delegate);
        try { key.linkToDeath(delegate.death, 0); }
        catch (RemoteException e) { delegate.release(); }
        return delegate;
    }

    private void release() {
        IBinder key = mConn.asBinder();
        if (!sServiceConnectDelegate.remove(key, this)) return;
        try { key.unlinkToDeath(death, 0); } catch (RuntimeException ignored) {}
    }

    private volatile boolean accepted, callbackSeen;
    private volatile long callbackAt = -1;
    public void watchRegistration() {
        if (!registration || accepted) return;
        accepted = true;
        if (callbackSeen) return;
        // Observe only. Never reconnect, replay an IPC or retain a released client.
        java.lang.ref.WeakReference<ServiceConnectionDelegate> weak = new java.lang.ref.WeakReference<>(this);
        NotificationChecks.afterBind(() -> {
            ServiceConnectionDelegate d = weak.get();
            if (d != null && getDelegate(d.mConn.asBinder()) == d && !d.callbackSeen)
                NotificationChecks.client(Client.registration_wait_5s);
        });
    }

    public void releaseRegistration() { releaseRegistration(true); }
    // client=true: guest called unbindService. false: bind never committed,
    // sandbox cleanup. Distinguishes who tore the registration bind down.
    public void releaseRegistration(boolean client) {
        if (!registration) return;
        if (trace != null) trace.note(client ? NotificationChecks.Registration.Step.release_client
                : NotificationChecks.Registration.Step.release_cleanup);
        NotificationChecks.client(client ? Client.registration_unbind_client
                : Client.registration_unbind_cleanup);
        // A Messenger reply bypasses Intent observation; absence here is not proof
        // of failure. Replaying TOKEN_REQUEST lacks the guest request identity and
        // reply channel, so only observe it; the keeper maintains GMS leases.
        if (callbackAt >= 0) NotificationChecks.client(
                NotificationChecks.replySince(callbackAt)
                        ? Client.registration_reply_before_release
                        : Client.registration_no_reply_before_release);
        release();
        long start = callbackAt;
        if (accepted && !callbackSeen) NotificationChecks.client(Client.registration_released_pending);
        else if (start >= 0) {
            long ms = android.os.SystemClock.elapsedRealtime() - start;
            NotificationChecks.client(ms < 100 ? Client.registration_release_fast : Client.registration_release_later);
        }
        NotificationChecks.client(Client.registration_unbound);
    }

    // Reflect on the public interface. The framework dispatcher implementation
    // can be private. Never retry a callback after invoking its target.
    private void forwardRegistration(IBinder service, IBinderSession session, boolean dead) throws RemoteException {
        if (getDelegate(mConn.asBinder()) != this) return;
        // Time from delivery to the framework dispatcher, not token success.
        callbackAt = service != null && !dead ? android.os.SystemClock.elapsedRealtime() : -1;
        if (trace != null) trace.note(dead ? NotificationChecks.Registration.Step.dead_service :
                service == null ? NotificationChecks.Registration.Step.null_service : NotificationChecks.Registration.Step.connected);
        callbackSeen = true;
        NotificationChecks.client(Client.registration_callback_enter);
        try {
            if (BuildCompat.isOreo()) {
                try {
                    Method connected = IServiceConnection.class.getMethod("connected",
                            ComponentName.class, IBinder.class, IBinderSession.class, boolean.class);
                    connected.invoke(mConn, mComponentName, service, session, dead);
                } catch (NoSuchMethodException legacy) {
                    BRIServiceConnectionO.get(mConn).connected(mComponentName, service, dead);
                }
            } else {
                mConn.connected(mComponentName, service);
            }
            NotificationChecks.client(dead ? Client.registration_dead : service == null ?
                    Client.registration_null : Client.registration_connected);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (trace != null) trace.note(NotificationChecks.Registration.Step.callback_error);
            callbackAt = -1;
            NotificationChecks.client(Client.registration_callback_error);
            if (e.getCause() instanceof RemoteException) throw (RemoteException)e.getCause();
        } catch (RemoteException e) {
            if (trace != null) trace.note(NotificationChecks.Registration.Step.callback_error);
            callbackAt = -1;
            NotificationChecks.client(Client.registration_callback_error);
            throw e;
        }
    }

    @Override
    public void connected(ComponentName name, IBinder service) throws RemoteException {
        connected(name, service, false);
    }

    public void connected(ComponentName name, IBinder service, IBinderSession session, boolean dead) throws RemoteException {
        if (registration) {
            forwardRegistration(service, session, dead);
            return;
        }
        try {
            Method m = mConn.getClass().getMethod(
                    "connected",
                    ComponentName.class,
                    IBinder.class,
                    IBinderSession.class,
                    boolean.class
            );
            m.invoke(mConn, mComponentName, service, session, dead);
            return;
        } catch (Throwable ignored) {
        }
        connected(name, service, dead);
    }

    public void connected(ComponentName name, IBinder service, boolean dead) throws RemoteException {
        if (registration) {
            forwardRegistration(service, null, dead);
            return;
        }
        if (BuildCompat.isOreo()) {
            try {
                Method m = mConn.getClass().getMethod(
                        "connected",
                        ComponentName.class,
                        IBinder.class,
                        IBinderSession.class,
                        boolean.class
                );
                m.invoke(mConn, mComponentName, service, null, dead);
                return;
            } catch (Throwable ignored) {
            }
            BRIServiceConnectionO.get(mConn).connected(mComponentName, service, dead);
        } else {
            mConn.connected(name, service);
        }
    }
}
