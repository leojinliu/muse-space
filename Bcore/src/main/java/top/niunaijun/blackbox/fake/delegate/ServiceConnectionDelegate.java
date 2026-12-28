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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import black.android.app.BRIServiceConnectionO;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class ServiceConnectionDelegate extends IServiceConnection.Stub {
    private static final Map<IBinder, ServiceConnectionDelegate> sServiceConnectDelegate = new ConcurrentHashMap<>();
    private final IServiceConnection mConn;
    private final ComponentName mComponentName;

    private final boolean registration;
    public boolean isRegistration() { return registration; }

    // 1.3.68: delayed registration unbind. On device the GMS
    // registration slot died by SIGKILL ~180ms after bind, right
    // after the Muse guest unbound (~100ms), despite bind, started
    // and foreground-service holds and with no AMS kill call. Holding
    // the guest bind open for 90s tests whether last-unbind triggers
    // GMS process cleanup; the async registration then has time to
    // complete inside the still-bound process.
    public static volatile long REG_UNBIND_DELAY_MS = 90_000L;
    private static final ScheduledExecutorService UNBIND_TIMER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "reg-unbind-delay");
                t.setDaemon(true);
                return t;
            });
    private ScheduledFuture<?> pendingUnbind;
    private Runnable pendingUnbindAction;
    private int unbindGeneration;

    // Returns 0 = newly delayed, 1 = already pending (timer reset),
    // -1 = not a registration connection (caller unbinds normally).
    public synchronized int delayUnbind(Runnable realUnbind) {
        if (!registration) return -1;
        boolean extended = pendingUnbind != null;
        if (extended) pendingUnbind.cancel(false);
        pendingUnbindAction = realUnbind;
        final int generation = ++unbindGeneration;
        pendingUnbind = UNBIND_TIMER.schedule(() -> fireDelayedUnbind(generation),
                REG_UNBIND_DELAY_MS, TimeUnit.MILLISECONDS);
        return extended ? 1 : 0;
    }

    private void fireDelayedUnbind(int generation) {
        Runnable action;
        synchronized (this) {
            if (generation != unbindGeneration || pendingUnbindAction == null) return;
            action = pendingUnbindAction;
            pendingUnbindAction = null;
            pendingUnbind = null;
        }
        try {
            action.run();
            NotificationChecks.client(Client.reg_unbind_released);
        } catch (RuntimeException | LinkageError e) {
            NotificationChecks.client(Client.reg_unbind_failed);
        }
    }

    // A rebind of the same connection during the delay cancels the
    // pending release; the bind simply stays open. Returns true when
    // a pending release was cancelled.
    public synchronized boolean cancelDelayedUnbind() {
        if (pendingUnbind == null) return false;
        pendingUnbind.cancel(false);
        pendingUnbind = null;
        pendingUnbindAction = null;
        unbindGeneration++;
        return true;
    }

    public synchronized boolean hasPendingUnbind() { return pendingUnbind != null; }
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
        // Connection owner died: no delayed release to fire later.
        cancelDelayedUnbind();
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
        cancelDelayedUnbind();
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
        // 1.3.83: descriptor category only, no binder wrapper.
        try {
            NotificationChecks.probeMessengerDescriptor(
                    service == null ? null : service.getInterfaceDescriptor());
        } catch (Throwable ignored) {
            NotificationChecks.probeMessengerDescriptor(null);
        }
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
