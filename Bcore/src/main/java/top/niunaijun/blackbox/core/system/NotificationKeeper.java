package top.niunaijun.blackbox.core.system;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.GuestWatch;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Event;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.core.system.user.BUserInfo;
import top.niunaijun.blackbox.core.system.user.BUserManagerService;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.ProxyService;

/** Release notification warmup only. Each attempt owns its binding and callbacks. */
final class NotificationKeeper {
    private static final int[] BACKOFF = {5, 20, 60};
    private final android.app.Service context;
    private final ScheduledExecutorService timer;
    private final ExecutorService workers;
    private final ExecutorService gmsWorkers = new java.util.concurrent.ThreadPoolExecutor(0, 16, 60, TimeUnit.SECONDS,
            new java.util.concurrent.SynchronousQueue<>());
    private GmsAttempt gmsInitializing;
    private final Map<Integer,Attempt> running = new HashMap<>();
    private final Set<Integer> stopped = new HashSet<>();
    private final Map<String,GmsAttempt> gms = new HashMap<>();
    private final Map<String,RegLease> regLeases = new HashMap<>();
    private final Map<Integer,java.util.List<ScheduledFuture<?>>> bgSamples = new HashMap<>();
    private final Map<Integer,Integer> bgGeneration = new HashMap<>();
    private static final String GMS = "com.google.android.gms";
    // Keep the 1.3.12 interval between background initializations. Never sleep
    // on the scheduler or delay a foreground resume behind an idle profile.
    private static final long GAP_MS = 600;
    private final java.util.ArrayDeque<Attempt> waiting = new java.util.ArrayDeque<>();
    private Attempt initializing;
    private ScheduledFuture<?> slow, wake;
    private long nextWarm;
    private ScheduledFuture<?> scan;
    private boolean closed;

    NotificationKeeper(android.app.Service context, ScheduledExecutorService timer) {
        // Muse initialization and GMS startup can block; leave room for both GMS roles and sampling.
        this(context,timer,Executors.newFixedThreadPool(4));
    }

    NotificationKeeper(android.app.Service context, ScheduledExecutorService timer, ExecutorService workers) {
        this.context = context;
        this.timer = timer;
        this.workers = workers;
    }

    synchronized void start() {
        if (closed || scan != null && !scan.isDone()) return;
        scan = timer.schedule(() -> discover(0),1,TimeUnit.SECONDS);
    }

    private void discover(int round) {
        boolean found = false;
        try {
            for (BUserInfo info : BUserManagerService.get().getUsers()) {
                if (info.id < 0 || !installed(info)) continue;
                found = true;
                synchronized (this) {
                    if (closed) return;
                    if (!stopped.contains(info.id) && !running.containsKey(info.id))
                        schedule(info,0,0);
                }
            }
        } catch (RuntimeException unavailable) { found = false; }
        if (!found) synchronized (this) {
            if (closed) return;
            NotificationChecks.record(Event.no_profiles);
            if (round < BACKOFF.length)
                scan = timer.schedule(() -> discover(round+1),BACKOFF[round],TimeUnit.SECONDS);
        }
    }

    private static boolean installed(BUserInfo info) {
        return BUserManagerService.get().getUserInfo(info.id) == info &&
                BPackageManagerService.get().isInstalled(MuseProcesses.PKG,info.id);
    }

    // Hold the monitor only for state transitions, not guest initialization.
    private void schedule(BUserInfo info, int failures, int delay) {
        Attempt a = new Attempt(info,failures);
        running.put(info.id,a);
        if (delay == 0) enqueue(a);
        else a.pending = timer.schedule(() -> enqueue(a),delay,TimeUnit.SECONDS);
    }

    private synchronized void enqueue(Attempt a) {
        if (!a.current()) return;
        waiting.addLast(a);
        drain();
    }

    private synchronized void drain() {
        if (closed || initializing != null || waiting.isEmpty()) return;
        long left = nextWarm - SystemClock.elapsedRealtime();
        if (left > 0) {
            if (wake == null) wake = timer.schedule(() -> {
                synchronized (NotificationKeeper.this) { wake = null; drain(); }
            },left,TimeUnit.MILLISECONDS);
            return;
        }
        Attempt a = waiting.removeFirst();
        initializing = a;
        a.started = true;
        // Slow application creation must not hold every subsequent profile.
        // Only release scheduling of the next profile. Do not retry or kill
        // the original guest, and ignore its eventual completion here.
        slow = timer.schedule(() -> finished(a,true),15,TimeUnit.SECONDS);
        workers.execute(() -> {
            try { a.begin(); }
            finally { finished(a,false); }
        });
    }

    private synchronized void finished(Attempt a, boolean delayed) {
        if (closed || initializing != a) return;
        if (delayed && a.current()) NotificationChecks.record(Event.warm_slow,a.info.id);
        if (slow != null) slow.cancel(false);
        slow = null;
        initializing = null;
        nextWarm = SystemClock.elapsedRealtime()+GAP_MS;
        drain();
    }

    // An already running guest may have appeared after discovery, or after
    // the retry budget expired. Never start a guest from a resume callback.
    synchronized void resumed(ProcessRecord caller) {
        if (caller != null) cancelBgSamples(caller.userId);
        if (closed || caller == null || !MuseProcesses.isMain(caller,caller.userId) ||
                stopped.contains(caller.userId)) return;
        Attempt old = running.get(caller.userId);
        // A real foreground resume during backoff can supply the exact
        // replacement immediately. Never race a bind that has already begun.
        if (old != null && !old.bound && !old.notStarted()) return;
        if (old != null && old.process == caller) {
            old.queueSample();
            NotificationChecks.process(Event.resume_bound,caller.userId,caller.diagnosticNumber);
            return;
        }
        workers.execute(() -> {
            int user = caller.userId;
            BUserInfo info = BUserManagerService.get().getUserInfo(user);
            if (info == null || !installed(info) ||
                    BProcessManagerService.get().findProcessRecord(MuseProcesses.PKG,MuseProcesses.PKG,user) != caller)
                return;
            Attempt next;
            synchronized (NotificationKeeper.this) {
                if (closed || stopped.contains(user) || running.get(user) != old) return;
                if (old != null && !old.bound && !old.notStarted()) return;
                int failures = old != null && old.notStarted() ? old.failures : 0;
                if (old != null) { stopGms(user); old.detach(); }
                next = new Attempt(info,failures);
                next.started = true;
                running.put(user,next);
                NotificationChecks.record(Event.resume_bind,user);
            }
            next.begin(caller);
        });
    }

    synchronized boolean holds(ProcessRecord owner) {
        if (owner == null || closed || stopped.contains(owner.userId)) return false;
        Attempt a = running.get(owner.userId);
        return a != null && a.bound && a.process == owner && a.live(owner);
    }

    synchronized void stop(int user) {
        stopped.add(user);
        stopGms(user);
        stopRegLeases(user);
        cancelBgSamples(user);
        Attempt a = running.remove(user);
        if (a != null) a.detach();
    }

    synchronized void close() {
        closed = true;
        if (scan != null) scan.cancel(false);
        if (slow != null) slow.cancel(false);
        if (wake != null) wake.cancel(false);
        for (GmsAttempt a : gms.values()) a.detach();
        gms.clear();
        for (RegLease lease : regLeases.values()) lease.detach();
        regLeases.clear();
        for (java.util.List<ScheduledFuture<?>> futures : bgSamples.values())
            for (ScheduledFuture<?> f : futures) f.cancel(false);
        bgSamples.clear();
        waiting.clear();
        initializing = null;
        for (Attempt a : running.values()) a.detach();
        running.clear();
        workers.shutdownNow();
        gmsWorkers.shutdownNow();
    }

    private final class Attempt implements ServiceConnection {
        final BUserInfo info;
        final int failures;
        ScheduledFuture<?> pending;
        boolean registered, bound, started;
        boolean notStarted() { return !started; }
        long since;
        ComponentName expected;
        ProcessRecord process;
        GuestWatch death;

        Attempt(BUserInfo info, int failures) { this.info=info; this.failures=failures; }
        boolean current() { return !closed && running.get(info.id)==this; }

        void begin() { begin(null); }

        void begin(ProcessRecord resumed) {
            Event failure = Event.process_unavailable;
            try {
                synchronized (NotificationKeeper.this) { if (!current()) return; }
                if (!installed(info)) {
                    synchronized (NotificationKeeper.this) {
                        if (current()) running.remove(info.id);
                    }
                    return;
                }
                String pkg = MuseProcesses.PKG;
                ProcessRecord p = resumed != null ? resumed : BProcessManagerService.get().startProcessLocked(pkg,pkg,info.id,-1,-1);
                if (p==null || !MuseProcesses.isMain(p,info.id) || !live(p)) { fail(failure); return; }
                synchronized (NotificationKeeper.this) { if (!current()) return; }
                failure = Event.init_failed;
                if (resumed == null) {
                    NotificationChecks.process(Event.warm_serial,info.id,p.diagnosticNumber);
                    p.bActivityThread.bindApplication();
                }
                if (!installed(info) || !live(p) ||
                        BProcessManagerService.get().findProcessRecord(pkg,pkg,info.id)!=p) {
                    fail(Event.bind_invalid);
                    return;
                }
                failure = Event.bind_declined;
                Intent intent = new Intent(ProxyService.ACTION_KEEP_ALIVE);
                ComponentName component = new ComponentName(BlackBoxCore.getHostPkg(),
                        ProxyManifest.getProxyService(p.bpid));
                intent.setComponent(component);
                intent.putExtra("keep_user", info.id);
                intent.putExtra("keep_slot", p.bpid);
                if (Build.VERSION.SDK_INT >= 29) intent.setIdentifier(UUID.randomUUID().toString());
                synchronized (NotificationKeeper.this) {
                    if (!current()) return;
                    expected = component;
                    process = p;
                    registered = true;
                    pending = timer.schedule(() -> {
                        synchronized (NotificationKeeper.this) { if (!bound) fail(Event.bind_timeout); }
                    },30,TimeUnit.SECONDS);
                    if (!context.bindService(intent,this,Context.BIND_AUTO_CREATE)) fail(failure);
                }
            } catch (Exception | LinkageError unavailable) { fail(failure); }
        }

        boolean live(ProcessRecord p) {
            return p.bActivityThread != null && p.bActivityThread.asBinder().isBinderAlive();
        }

        @Override public void onServiceConnected(ComponentName name,IBinder binder) {
            synchronized (NotificationKeeper.this) {
                if (!current() || !registered || bound) return;
                if (name == null || !expected.getPackageName().equals(name.getPackageName()) ||
                        !expected.getClassName().equals(name.getClassName()) ||
                        binder == null || !binder.isBinderAlive() || !live(process)) {
                    fail(Event.bind_invalid);
                    return;
                }
                // Android may leave a ServiceConnection registered after the
                // guest vanishes. Race both signals through the same attempt.
                final IBinder endpoint = process.bActivityThread.asBinder();
                death = GuestWatch.start(endpoint, workers, () -> {
                    synchronized (NotificationKeeper.this) {
                        if (current() && !endpoint.isBinderAlive()) fail(Event.binding_lost);
                    }
                });
                if (!current()) return;
                bound = true;
                since = SystemClock.elapsedRealtime();
                pending.cancel(false);
                NotificationChecks.process(Event.bound,info.id,process.diagnosticNumber);
                queueSample();
                startGms(this);
                try { workers.execute(() -> PushReceiver.inspect(process)); }
                catch (java.util.concurrent.RejectedExecutionException ignored) {}
            }
        }
        @Override public void onServiceDisconnected(ComponentName name) { fail(Event.disconnected); }
        @Override public void onBindingDied(ComponentName name) { fail(Event.disconnected); }
        @Override public void onNullBinding(ComponentName name) { fail(Event.bind_invalid); }

        // One delayed sample per live binding, then a slow periodic sample
        // so a long-lived binding still reports GMS main/persistent liveness.
        // 300s keeps the bounded diagnostic ring from being flooded.
        private ScheduledFuture<?> sample;
        private boolean sampled;
        void queueSample() {
            if (sample != null && !sample.isDone()) return;
            try {
                sample = timer.schedule(() -> {
                    synchronized (NotificationKeeper.this) {
                        if (!current() || !bound) return;
                        sampled = true;
                        try { workers.execute(() -> PushReceiver.sample(process)); }
                        catch (java.util.concurrent.RejectedExecutionException ignored) {}
                        sample = null;
                        queueSample();
                    }
                },sampled ? 300 : 90,TimeUnit.SECONDS);
            } catch (java.util.concurrent.RejectedExecutionException ignored) {}
        }

        void detach() {
            waiting.remove(this);
            if (sample != null) sample.cancel(false);
            if (death != null) { death.close(); death = null; }
            if (pending!=null) pending.cancel(false);
            if (registered) {
                registered=false;
                try { context.unbindService(this); } catch (RuntimeException ignored) {}
            }
        }

        void fail(Event event) {
            synchronized (NotificationKeeper.this) {
                if (!current()) return;
                running.remove(info.id);
                stopGms(info.id);
                NotificationChecks.record(event,info.id);
                detach();
                int count=bound && SystemClock.elapsedRealtime()-since>=60000 ? 0 : failures;
                if (count >= BACKOFF.length) {
                    NotificationChecks.record(Event.retries_exhausted,info.id);
                    return;
                }
                NotificationChecks.record(Event.retry_pending,info.id);
                schedule(info,count+1,BACKOFF[count]);
            }
        }
    }
    // A GMS lease exists only while the matching Muse lease is confirmed.
    private void startGms(Attempt owner) {
        if (!owner.current() || !owner.bound) return;
        try {
            if (!BPackageManagerService.get().isInstalled(GMS, owner.info.id)) return;
        } catch (RuntimeException | LinkageError unavailable) { return; }
        // Start :persistent (the MCS holder) first and stagger the main
        // process: on device the persistent process never appeared when both
        // GMS processes of a profile initialized concurrently, while the
        // main process always won. The stagger is not a retry.
        if (!gms.containsKey(owner.info.id + "/" + GMS + ":persistent")) scheduleGms(owner, GMS + ":persistent", 0, 0);
        if (!gms.containsKey(owner.info.id + "/" + GMS)) scheduleGms(owner, GMS, 0, 4, false);
    }

    private void scheduleGms(Attempt owner, String name, int failures, int delay) {
        scheduleGms(owner, name, failures, delay, true);
    }

    private void scheduleGms(Attempt owner, String name, int failures, int delay, boolean retry) {
        GmsAttempt a = new GmsAttempt(owner, name, failures);
        gms.put(a.key(), a);
        a.stage("attempt_scheduled");
        if (retry && delay > 0) NotificationChecks.record(delay == 5 ? Event.gms_retry_5s : delay == 20 ? Event.gms_retry_20s : delay == 60 ? Event.gms_retry_60s : Event.gms_retry_300s, owner.info.id);
        a.pending = timer.schedule(() -> {
            synchronized (NotificationKeeper.this) {
                if (!a.current()) { a.stage("attempt_stale"); return; }
                a.watchdog = timer.schedule(() -> {
                    synchronized (NotificationKeeper.this) {
                        if (a.current() && !a.leaseRequested) {
                            a.stage("attempt_stuck");
                            a.fail();
                        }
                    }
                }, 45, TimeUnit.SECONDS);
                try { gmsWorkers.execute(a::begin); }
                catch (java.util.concurrent.RejectedExecutionException ignored) { a.stage("attempt_rejected"); a.fail(); }
            }
        }, delay + (retry && delay > 0 ? (owner.info.id % 21 * 13) % 21 : 0), TimeUnit.SECONDS);
    }

    private void stopGms(int user) {
        for (String name : new String[]{GMS, GMS + ":persistent"}) {
            GmsAttempt a = gms.remove(user + "/" + name);
            if (a != null) a.detach();
        }
    }

    private final class GmsAttempt implements ServiceConnection {
        final Attempt owner;
        final int failures;
        final String name;
        ProcessRecord process;
        ComponentName expected;
        ScheduledFuture<?> pending, watchdog;
        GuestWatch death;
        boolean registered, bound, leaseRequested;
        long since;

        GmsAttempt(Attempt owner, String name, int failures) { this.owner = owner; this.name = name; this.failures = failures; }
        String key() { return owner.info.id + "/" + name; }
        boolean current() {
            return !closed && !stopped.contains(owner.info.id) && owner.current() && owner.bound
                    && gms.get(key()) == this;
        }
        void stage(String stage) {
            NotificationChecks.record(Event.valueOf("gms_" + (name.equals(GMS) ? "main_" : "persistent_") + stage), owner.info.id);
        }
        void begin() {
            stage("attempt_started");
            String failure = "start_exception";
            try {
                synchronized (NotificationKeeper.this) { if (!current()) { stage("attempt_stale"); return; } }
                if (!installed(owner.info) || !BPackageManagerService.get().isInstalled(GMS, owner.info.id)) {
                    stage("start_unavailable"); fail(); return;
                }
                stage("start_call");
                ProcessRecord p = BProcessManagerService.get().startProcessLocked(GMS, name, owner.info.id, -1, -1);
                if (p == null) { stage("start_null"); fail(); return; }
                if (p.userId != owner.info.id || !GMS.equals(p.getPackageName()) || !name.equals(p.processName)) { stage("start_mismatch"); fail(); return; }
                if (!owner.live(p)) { stage("start_dead"); fail(); return; }
                synchronized (NotificationKeeper.this) { if (!current()) { stage("attempt_stale"); return; } }
                failure = "bind_exception";
                synchronized (NotificationKeeper.this) {
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
                    while (current() && gmsInitializing != null) {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0) { fail(); return; }
                        TimeUnit.NANOSECONDS.timedWait(NotificationKeeper.this, remaining);
                    }
                    if (!current()) { stage("attempt_stale"); return; }
                    gmsInitializing = this;
                }
                long bindStart = SystemClock.elapsedRealtime();
                try {
                    stage("bind_call");
                    p.bActivityThread.bindApplication();
                    stage("bind_returned");
                    long duration = SystemClock.elapsedRealtime() - bindStart;
                    stage(duration < 10000 ? "bind_lt10" : duration < 45000 ? "bind_10_45" : "bind_over45");
                } finally {
                    synchronized (NotificationKeeper.this) { releaseInit(); }
                }
                synchronized (NotificationKeeper.this) { if (!current()) { stage("attempt_stale"); return; } }
                if (!installed(owner.info) || !BPackageManagerService.get().isInstalled(GMS, owner.info.id) ||
                        !owner.live(p) || BProcessManagerService.get().findProcessRecord(GMS, name, owner.info.id) != p) {
                    stage("bind_invalid"); fail(); return;
                }
                failure = "lease_exception";
                Intent intent = new Intent(ProxyService.ACTION_KEEP_ALIVE);
                ComponentName component = new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyService(p.bpid));
                intent.setComponent(component);
                intent.putExtra("keep_user", owner.info.id);
                intent.putExtra("keep_slot", p.bpid);
                if (Build.VERSION.SDK_INT >= 29) intent.setIdentifier(UUID.randomUUID().toString());
                synchronized (NotificationKeeper.this) {
                    if (!current()) { stage("attempt_stale"); return; }
                    process = p; expected = component; registered = true;
                    pending = timer.schedule(() -> { synchronized (NotificationKeeper.this) { if (!bound) fail(Event.gms_lease_timeout); } }, 30, TimeUnit.SECONDS);
                    leaseRequested = true;
                    if (watchdog != null) watchdog.cancel(false);
                    stage("lease_requested");
                    // Preserve lease importance: the observed ANRs do not establish that this flag causes them.
                    NotificationChecks.process(Event.gms_lease_requested, owner.info.id, p.diagnosticNumber);
                    if (!context.bindService(intent, this, Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT)) fail(Event.gms_lease_declined);
                }
            } catch (Exception | LinkageError error) { stage(failure); fail(); }
        }
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            synchronized (NotificationKeeper.this) {
                if (!current() || !registered || bound) return;
                if (name == null || !expected.equals(name) || binder == null || !binder.isBinderAlive() ||
                        !owner.live(process) || BProcessManagerService.get().findProcessRecord(GMS, this.name, owner.info.id) != process) { fail(); return; }
                IBinder endpoint = process.bActivityThread.asBinder();
                death = GuestWatch.start(endpoint, workers, () -> {
                    synchronized (NotificationKeeper.this) { if (current() && !endpoint.isBinderAlive()) fail(); }
                });
                if (!current()) return;
                bound = true; since = SystemClock.elapsedRealtime();
                stage("lease_bound");
                NotificationChecks.process(Event.gms_lease_bound, owner.info.id, process.diagnosticNumber);
                pending.cancel(false);
            }
        }
        @Override public void onServiceDisconnected(ComponentName name) { fail(Event.gms_lease_disconnected); }
        @Override public void onBindingDied(ComponentName name) { fail(Event.gms_lease_disconnected); }
        @Override public void onNullBinding(ComponentName name) { fail(Event.gms_lease_null); }
        void releaseInit() {
            // detach() callers hold the monitor today; do not depend on it.
            synchronized (NotificationKeeper.this) {
                if (gmsInitializing == this) { gmsInitializing = null; NotificationKeeper.this.notifyAll(); }
            }
        }
        void detach() {
            if (pending != null) pending.cancel(false);
            if (watchdog != null) watchdog.cancel(false);
            releaseInit();
            if (death != null) { death.close(); death = null; }
            if (registered) { registered = false; try { context.unbindService(this); } catch (RuntimeException ignored) {} }
        }
        void fail() { fail(Event.gms_lease_failed); }
        void fail(Event event) {
            synchronized (NotificationKeeper.this) {
                if (!current()) return;
                stage("lease_failed");
                NotificationChecks.process(event, owner.info.id, process == null ? 0 : process.diagnosticNumber);
                long alive = bound ? SystemClock.elapsedRealtime() - since : 0;
                if (bound) NotificationChecks.process(alive < 10000 ? Event.gms_alive_lt10 : alive < 60000 ? Event.gms_alive_10_60 : alive < 300000 ? Event.gms_alive_60_300 : Event.gms_alive_over300, owner.info.id, process.diagnosticNumber);
                gms.remove(key());
                detach();
                int count = bound && alive >= 10000 ? 0 : failures;
                // Push dies with GMS, so never give up entirely: after the
                // short backoff, keep retrying at a long interval.
                if (count < BACKOFF.length) scheduleGms(owner, name, bound && alive >= 10000 ? 0 : count + 1, BACKOFF[count]);
                else scheduleGms(owner, name, BACKOFF.length, 300);
            }
        }
    }

    // 1.3.60: hold the GMS registration worker process itself. The 60s
    // grace only delays service destruction inside the guest; if the
    // process is reclaimed first, the async registration dies with it.
    // Lease the resolved registration slot from the server until a reply
    // or NEW_TOKEN is observed, the process dies, or 120s pass.
    synchronized void registrationBind(int user, String processName, ProcessRecord process) {
        // 1.3.63: record the gate outcome before any early return; the
        // 1.3.62 log had no reg_* events at all, so a silent return here
        // was indistinguishable from never being called.
        if (process == null) {
            NotificationChecks.record(Event.reg_gate_process_null, user);
            return;
        }
        if (processName == null) {
            NotificationChecks.process(Event.reg_gate_name_null, user, process.diagnosticNumber);
            processName = process.processName != null ? process.processName : process.getPackageName();
        }
        Event category = GMS.equals(processName) ? Event.reg_proc_main :
                (GMS + ":persistent").equals(processName) ? Event.reg_proc_persistent : Event.reg_proc_other;
        NotificationChecks.process(category, user, process.diagnosticNumber);
        if (closed) {
            NotificationChecks.process(Event.reg_gate_keeper_closed, user, process.diagnosticNumber);
            return;
        }
        if (stopped.contains(user)) {
            NotificationChecks.process(Event.reg_gate_keeper_stopped, user, process.diagnosticNumber);
            return;
        }
        String key = user + "/" + processName;
        RegLease existing = regLeases.get(key);
        if (existing != null && existing.process == process && !existing.released) {
            existing.extend();
            NotificationChecks.process(Event.reg_lease_extended, user, process.diagnosticNumber);
            return;
        }
        if (existing != null) { regLeases.remove(key); existing.detach(); }
        RegLease lease = new RegLease(user, processName, process);
        regLeases.put(key, lease);
        NotificationChecks.process(Event.reg_lease_requested, user, process.diagnosticNumber);
        lease.begin();
    }

    synchronized void registrationReply(int user) {
        java.util.Iterator<Map.Entry<String,RegLease>> it = regLeases.entrySet().iterator();
        while (it.hasNext()) {
            RegLease lease = it.next().getValue();
            if (lease.user != user) continue;
            it.remove();
            NotificationChecks.process(Event.reg_lease_released_reply, user, lease.process.diagnosticNumber);
            lease.detach();
        }
    }

    private void stopRegLeases(int user) {
        java.util.Iterator<Map.Entry<String,RegLease>> it = regLeases.entrySet().iterator();
        while (it.hasNext()) {
            RegLease lease = it.next().getValue();
            if (lease.user != user) continue;
            it.remove();
            lease.detach();
        }
    }

    private final class RegLease implements ServiceConnection {
        final int user;
        final String name;
        final ProcessRecord process;
        ComponentName expected;
        ScheduledFuture<?> timeout, retry;
        GuestWatch death;
        boolean registered, bound, released, declinedRecorded;
        boolean holdStarted, holdForeground, holdFailRecorded, fgsFailRecorded, exitNoted, detached;
        int attempts;

        RegLease(int user, String name, ProcessRecord process) {
            this.user = user; this.name = name; this.process = process;
        }
        String key() { return user + "/" + name; }
        boolean current() {
            return !closed && !released && regLeases.get(key()) == this;
        }
        void begin() {
            scheduleTimeout();
            IBinder endpoint = process.bActivityThread != null ? process.bActivityThread.asBinder() : null;
            if (endpoint != null) {
                death = GuestWatch.start(endpoint, workers, () -> {
                    synchronized (NotificationKeeper.this) {
                        if (current() && !endpoint.isBinderAlive()) release(Event.reg_lease_released_death);
                    }
                });
            }
            try { gmsWorkers.execute(this::bindWhenReady); }
            catch (java.util.concurrent.RejectedExecutionException ignored) { release(Event.reg_lease_failed); }
        }
        void extend() {
            scheduleTimeout();
            // A hold start refused earlier (e.g. background start
            // restriction) gets another chance on each repeated bind.
            if (!holdStarted) startHoldLocked();
        }
        private Intent holdIntent(String action) {
            Intent intent = new Intent(action);
            intent.setComponent(new ComponentName(BlackBoxCore.getHostPkg(),
                    ProxyManifest.getProxyService(process.bpid)));
            intent.putExtra("keep_user", user);
            intent.putExtra("keep_slot", process.bpid);
            return intent;
        }
        // 1.3.65: started-service hold on the registration slot, in
        // addition to the BIND_IMPORTANT lease bind. On device the slot
        // process died ~100-200ms after reg_lease_bound despite the
        // bind; a started service keeps it out of the empty/cached
        // state Android reaps first. Caller holds the keeper monitor;
        // initLock has already completed, so the slot can validate.
        // 1.3.66: the started hold still died by signal ~150ms after
        // bound, so dispatch a foreground-service hold first (the slot
        // calls startForeground before validating, then drops it if
        // the hold is not ours). reg_hold_fgs_ok means the dispatch was
        // accepted; the slot-side result is gms_bind_hold_fgs_ok/failed
        // in the guest ring. Any dispatch failure falls back to the
        // 1.3.65 started hold, and extend() retries either path.
        private void startHoldLocked() {
            if (holdStarted || detached) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    if (context.startForegroundService(
                            holdIntent(ProxyService.ACTION_REG_HOLD_FGS)) != null) {
                        holdStarted = true;
                        holdForeground = true;
                        NotificationChecks.process(Event.reg_hold_fgs_ok, user,
                                process.diagnosticNumber);
                        return;
                    }
                } catch (RuntimeException failure) { /* recorded below */ }
                if (!fgsFailRecorded) {
                    fgsFailRecorded = true;
                    NotificationChecks.process(Event.reg_hold_fgs_failed, user,
                            process.diagnosticNumber);
                }
            }
            try {
                if (context.startService(holdIntent(ProxyService.ACTION_REG_HOLD)) != null) {
                    holdStarted = true;
                    NotificationChecks.process(Event.reg_hold_start_ok, user,
                            process.diagnosticNumber);
                    return;
                }
            } catch (RuntimeException failure) { /* recorded below */ }
            if (!holdFailRecorded) {
                holdFailRecorded = true;
                NotificationChecks.process(Event.reg_hold_start_failed, user,
                        process.diagnosticNumber);
            }
        }
        private boolean processAlive() {
            return process.bActivityThread != null
                    && process.bActivityThread.asBinder().isBinderAlive();
        }
        // Stop via a REG_HOLD_STOP start intent -> stopSelf(holdStartId)
        // in the slot, never context.stopService: that would destroy
        // ProxyService even when a guest service started it in the same
        // slot. A background-restricted stop start is retried on the
        // keeper timer; the hold is bounded by the process lifetime
        // either way. Caller holds the keeper monitor.
        private void stopHoldLocked(int attempt) {
            if (!holdStarted) return;
            // The slot drops foreground (stopForeground) and stops
            // itself on REG_HOLD_STOP, whichever hold kind it has.
            Event stopped = holdForeground ? Event.reg_hold_fgs_stopped : Event.reg_hold_stopped;
            Event stopFailed = holdForeground ? Event.reg_hold_fgs_stop_failed
                    : Event.reg_hold_stop_failed;
            if (!processAlive()) { holdStarted = false; holdForeground = false; return; }
            try {
                if (context.startService(holdIntent(ProxyService.ACTION_REG_HOLD_STOP)) != null) {
                    holdStarted = false;
                    holdForeground = false;
                    NotificationChecks.process(stopped, user,
                            process.diagnosticNumber);
                    return;
                }
            } catch (RuntimeException failure) { /* retry below */ }
            if (attempt >= 12) {
                holdStarted = false;
                holdForeground = false;
                NotificationChecks.process(stopFailed, user,
                        process.diagnosticNumber);
                return;
            }
            try {
                timer.schedule(() -> {
                    synchronized (NotificationKeeper.this) { stopHoldLocked(attempt + 1); }
                }, 30, TimeUnit.SECONDS);
            } catch (RuntimeException unavailable) {
                holdStarted = false;
                holdForeground = false;
                NotificationChecks.process(stopFailed, user,
                        process.diagnosticNumber);
            }
        }
        // Record the OS exit-reason category once, if the slot process
        // actually died. Async lookup in ExitDiagnostics; never blocks
        // release. Caller holds the keeper monitor.
        private void noteExitIfDeadLocked() {
            if (exitNoted || process.bActivityThread == null || processAlive()) return;
            exitNoted = true;
            try { ExitDiagnostics.registrationEnded(process); }
            catch (RuntimeException | LinkageError ignored) { }
        }
        private void scheduleTimeout() {
            if (timeout != null) timeout.cancel(false);
            timeout = timer.schedule(() -> {
                synchronized (NotificationKeeper.this) {
                    if (current()) release(Event.reg_lease_timeout);
                }
            }, 120, TimeUnit.SECONDS);
        }
        private void bindWhenReady() {
            // A freshly started registration process may still be
            // initializing; the keep-alive onBind refuses until init.
            try {
                if (process.initLock != null) process.initLock.block(30000);
            } catch (RuntimeException ignored) { }
            synchronized (NotificationKeeper.this) {
                if (!current() || bound) return;
                if (process.bActivityThread == null || !process.bActivityThread.asBinder().isBinderAlive()) {
                    release(Event.reg_lease_released_death);
                    return;
                }
                startHoldLocked();
                Intent intent = new Intent(ProxyService.ACTION_KEEP_ALIVE);
                ComponentName component = new ComponentName(BlackBoxCore.getHostPkg(),
                        ProxyManifest.getProxyService(process.bpid));
                intent.setComponent(component);
                intent.putExtra("keep_user", user);
                intent.putExtra("keep_slot", process.bpid);
                if (Build.VERSION.SDK_INT >= 29) intent.setIdentifier(UUID.randomUUID().toString());
                expected = component;
                attempts++;
                try {
                    registered = context.bindService(intent, this,
                            Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
                } catch (RuntimeException failure) { registered = false; }
                if (!registered) scheduleRetry();
            }
        }
        private void scheduleRetry() {
            if (!declinedRecorded) {
                declinedRecorded = true;
                NotificationChecks.process(Event.reg_lease_declined, user, process.diagnosticNumber);
            }
            if (attempts >= 12) { release(Event.reg_lease_failed); return; }
            retry = timer.schedule(() -> {
                synchronized (NotificationKeeper.this) {
                    if (!current() || bound) return;
                }
                try { gmsWorkers.execute(this::bindWhenReady); }
                catch (java.util.concurrent.RejectedExecutionException ignored) { }
            }, 5, TimeUnit.SECONDS);
        }
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            synchronized (NotificationKeeper.this) {
                if (!current() || bound) return;
                if (name == null || !expected.equals(name) || binder == null || !binder.isBinderAlive()) {
                    scheduleRetry();
                    return;
                }
                bound = true;
                NotificationChecks.process(Event.reg_lease_bound, user, process.diagnosticNumber);
            }
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            synchronized (NotificationKeeper.this) {
                if (current()) release(Event.reg_lease_released_death);
            }
        }
        @Override public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }
        @Override public void onNullBinding(ComponentName name) {
            synchronized (NotificationKeeper.this) {
                if (current() && !bound) {
                    if (registered) {
                        registered = false;
                        try { context.unbindService(this); } catch (RuntimeException ignored) { }
                    }
                    scheduleRetry();
                }
            }
        }
        // Caller holds the keeper monitor.
        void release(Event event) {
            if (released) return;
            regLeases.remove(key(), this);
            NotificationChecks.process(event, user, process.diagnosticNumber);
            detach();
        }
        void detach() {
            if (detached) return;
            detached = true;
            released = true;
            if (timeout != null) timeout.cancel(false);
            if (retry != null) retry.cancel(false);
            if (death != null) { death.close(); death = null; }
            noteExitIfDeadLocked();
            stopHoldLocked(0);
            if (registered) {
                registered = false;
                try { context.unbindService(this); } catch (RuntimeException ignored) { }
            }
        }
    }

    // Server-side foreground->background sampling. Guest-side probes die
    // with the guest main process; these samples run in the daemon, so
    // GMS liveness after returning to the desktop is still recorded.
    synchronized void guestBackground(int user) {
        if (closed || stopped.contains(user)) return;
        cancelBgSamples(user);
        int generation = bgGeneration.merge(user, 1, Integer::sum);
        NotificationChecks.record(Event.bg_transition, user);
        java.util.List<ScheduledFuture<?>> futures = new java.util.ArrayList<>();
        int[] delays = {15, 90, 300};
        Event[] markers = {Event.bg_sample_15, Event.bg_sample_90, Event.bg_sample_300};
        for (int i = 0; i < delays.length; i++) {
            final Event marker = markers[i];
            futures.add(timer.schedule(() -> sampleBackground(user, generation, marker),
                    delays[i], TimeUnit.SECONDS));
        }
        bgSamples.put(user, futures);
    }

    private void cancelBgSamples(int user) {
        bgGeneration.merge(user, 1, Integer::sum);
        java.util.List<ScheduledFuture<?>> futures = bgSamples.remove(user);
        if (futures != null) for (ScheduledFuture<?> f : futures) f.cancel(false);
    }

    private void sampleBackground(int user, int generation, Event marker) {
        synchronized (this) {
            if (closed || bgGeneration.getOrDefault(user, 0) != generation) return;
        }
        try {
            NotificationChecks.record(marker, user);
            ProcessRecord main = null, persistent = null, other = null;
            for (ProcessRecord p : BProcessManagerService.get().getPackageProcessAsUser(GMS, user)) {
                if (p.userId != user || !GMS.equals(p.getPackageName())) continue;
                if (p.bActivityThread == null || !p.bActivityThread.asBinder().isBinderAlive()) continue;
                if (GMS.equals(p.processName)) main = p;
                else if ((GMS + ":persistent").equals(p.processName)) persistent = p;
                else if (other == null) other = p;
            }
            // Process numbers show continuity across samples: the same
            // number at +15/+90/+300 is the same surviving process.
            NotificationChecks.process(main != null ? Event.bg_main_live : Event.bg_main_idle,
                    user, main != null ? main.diagnosticNumber : 0);
            NotificationChecks.process(persistent != null ? Event.bg_persistent_live : Event.bg_persistent_idle,
                    user, persistent != null ? persistent.diagnosticNumber : 0);
            NotificationChecks.process(other != null ? Event.bg_other_live : Event.bg_other_idle,
                    user, other != null ? other.diagnosticNumber : 0);
        } catch (Exception | LinkageError ignored) { }
    }

}
