package top.niunaijun.blackbox.core.system;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.DualPause;
import top.niunaijun.blackbox.SpaceTrace;
import top.niunaijun.blackbox.core.IBActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.notification.BNotificationManagerService;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ApplicationThreadCompat;
import top.niunaijun.blackbox.utils.compat.BundleCompat;
import top.niunaijun.blackbox.utils.provider.ProviderCall;


public class BProcessManagerService implements ISystemService {
    public static final String TAG = "BProcessManager";

    public static BProcessManagerService sBProcessManagerService = new BProcessManagerService();
    private final Map<Integer, Map<String, ProcessRecord>> mProcessMap = new HashMap<>();
    private final List<ProcessRecord> mPidsSelfLocked = java.util.Collections.synchronizedList(new ArrayList<>());
    private final Object mProcessLock = new Object();

    public static BProcessManagerService get() {
        return sBProcessManagerService;
    }

    // Guarded by mProcessLock. Keep in-flight GMS records private until
    // provider initialization AND client attachment have both returned.
    private static final class GmsStart {
        final ProcessRecord record;
        final Thread owner = Thread.currentThread();
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        boolean cancelled;
        GmsStart(ProcessRecord record) { this.record = record; }
    }
    private final List<GmsStart> startingGms = new ArrayList<>();

    private boolean slotReserved(int slot) {
        for (GmsStart start : startingGms) if (start.record.bpid == slot) return true;
        return false;
    }

    private List<ProcessRecord> occupiedSlots() {
        List<ProcessRecord> all = new ArrayList<>(mPidsSelfLocked);
        for (GmsStart start : startingGms) all.add(start.record);
        return all;
    }

    private void cancelStarts(String pkg, int user) {
        if (!"com.google.android.gms".equals(pkg)) return;
        for (GmsStart start : startingGms) {
            if (user >= 0 && start.record.userId != user) continue;
            // Keep the slot reserved until the original IPC exits. A late
            // provider reply cannot be allowed to overwrite a new occupant.
            start.cancelled = true;
            start.done.countDown();
        }
    }

    public ProcessRecord startProcessLocked(String packageName, String processName, int userId, int bpid, int callingPid) {
        if ("com.google.android.gms".equals(packageName))
            return startGms(processName, userId, bpid, callingPid, () -> true);
        ApplicationInfo info = BPackageManagerService.get().getApplicationInfo(packageName, 0, userId);
        if (info == null)
            return null;
        ProcessRecord app;
        int buid = BUserHandle.getUid(userId, BPackageManagerService.get().getAppId(packageName));
        synchronized (mProcessLock) {
            Map<String, ProcessRecord> bProcess = mProcessMap.get(buid);

            if (bProcess == null) {
                bProcess = new HashMap<>();
            }
            if (bpid == -1) {
                app = bProcess.get(processName);
                if (app != null) {
                    // Initialization is serialized by mProcessLock. A reentrant
                    // lookup cannot wait for the outer call to finish here.
                    if (app.bActivityThread == null) return null;
                    if (app.bActivityThread.asBinder().isBinderAlive()) return app;
                    onProcessDie(app);
                }
                bpid = getUsingBPidL();
                Slog.d(TAG, "init bUid = " + buid + ", bPid = " + bpid);
            }
            if (bpid == -1) throw new RuntimeException("No processes available");
            if (slotReserved(bpid)) return null;
            app = new ProcessRecord(info, processName);
            app.uid = Process.myUid();
            app.bpid = bpid;
            app.buid = BPackageManagerService.get().getAppId(packageName);
            app.callingBUid = getBUidByPidOrPackageName(callingPid, packageName);
            app.userId = userId;
            if (SpaceTrace.shortcuts() && MuseProcesses.isMain(app, userId))
                app.museOwner = DualPause.ownerOf(userId);


            mPidsSelfLocked.add(app);

            synchronized (mProcessMap) {
                bProcess.put(processName, app);
                mProcessMap.put(buid, bProcess);
            }
            boolean initialized = false;
            try {
                initialized = initAppProcessL(app);
            } finally {
                // Don't leave a retry waiting on an unfinished record under mProcessLock.
                if (!initialized) {
                    synchronized (mProcessMap) {
                        MuseProcesses.removeExact(mProcessMap, buid, app);
                    }
                    mPidsSelfLocked.remove(app);
                    // Wake registration workers even if the provider never replied.
                    if (app.initLock != null) app.initLock.open();
                }
            }
            if (!initialized) return null;
            createProc(app);
            if (app.pid <= 0)
                app.pid = getPid(BlackBoxCore.getContext(), ProxyManifest.getProcessName(app.bpid));
        }
        return app;
    }

    private ProcessRecord startGms(String name, int user, int slot, int caller,
                                   java.util.function.BooleanSupplier allowed) {
        if (Thread.holdsLock(mProcessLock) || name == null) return null;
        String pkg = "com.google.android.gms";
        ApplicationInfo info = BPackageManagerService.get().getApplicationInfo(pkg, 0, user);
        if (info == null) return null;
        int appId = BPackageManagerService.get().getAppId(pkg);
        if (appId < 0) return null;
        int key = BUserHandle.getUid(user, appId);
        GmsStart pending = null;
        synchronized (mProcessLock) {
            if (!allowed.getAsBoolean()) return null;
            ProcessRecord live = findProcessRecord(pkg, name, user);
            if (live != null) {
                if (live.bActivityThread != null && live.bActivityThread.asBinder().isBinderAlive())
                    return slot < 0 || slot == live.bpid ? live : null;
                onProcessDie(live);
            }
            for (GmsStart start : startingGms) {
                if (start.record.userId == user && name.equals(start.record.processName)) {
                    if (start.cancelled || start.owner == Thread.currentThread() ||
                            (slot >= 0 && slot != start.record.bpid)) return null;
                    pending = start;
                    break;
                }
            }
            if (pending == null) {
                if (slot == -1) slot = getUsingBPidL();
                if (slot == -1) {
                    if (pkg.equals(name)) NotificationChecks.record(NotificationChecks.Event.gms_main_start_slots_full, user);
                    else if ((pkg + ":persistent").equals(name))
                        NotificationChecks.record(NotificationChecks.Event.gms_persistent_start_slots_full, user);
                    throw new RuntimeException("No processes available");
                }
                if (slot < 0 || slot >= ProxyManifest.FREE_COUNT || slotReserved(slot)) return null;
                for (ProcessRecord r : mPidsSelfLocked) if (r.bpid == slot) return null;
                ProcessRecord record = new ProcessRecord(info, name);
                record.uid = Process.myUid();
                record.bpid = slot;
                record.buid = appId;
                record.callingBUid = getBUidByPidOrPackageName(caller, pkg);
                record.userId = user;
                pending = new GmsStart(record);
                startingGms.add(pending);
            }
        }

        ProcessRecord app = pending.record;
        if (pending.owner != Thread.currentThread()) {
            // Only a duplicate for this exact profile/process may wait.
            try {
                if (!pending.done.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) return null;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
            synchronized (mProcessLock) {
                return !pending.cancelled && allowed.getAsBoolean() && findProcessRecord(pkg,name,user) == app &&
                        app.bActivityThread != null && app.bActivityThread.asBinder().isBinderAlive() ? app : null;
            }
        }

        try {
            // Both provider.call and getActivityThread can block indefinitely.
            if (!initAppProcessL(app)) return null;
            if (app.pid <= 0)
                app.pid = getPid(BlackBoxCore.getContext(), ProxyManifest.getProcessName(app.bpid));
            synchronized (mProcessLock) {
                if (pending.cancelled || BPackageManagerService.get().getAppId(pkg) != appId ||
                        !allowed.getAsBoolean() || findProcessRecord(pkg,name,user) != null ||
                        app.bActivityThread == null || !app.bActivityThread.asBinder().isBinderAlive()) return null;
                createProc(app);
                mPidsSelfLocked.add(app);
                synchronized (mProcessMap) {
                    mProcessMap.computeIfAbsent(key, ignored -> new HashMap<>()).put(name,app);
                }
                NotificationChecks.process(NotificationChecks.Event.gms_started,user,app.diagnosticNumber);
                NotificationChecks.process(gmsClass(true,name),user,app.diagnosticNumber);
                return app;
            }
        } finally {
            synchronized (mProcessLock) {
                startingGms.remove(pending);
                if (app.initLock != null) app.initLock.open();
                pending.done.countDown();
            }
        }
    }

    private int getUsingBPidL() {
        ActivityManager manager = (ActivityManager) BlackBoxCore.getContext().getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> runningAppProcesses = manager.getRunningAppProcesses();
        Set<Integer> usingPs = new HashSet<>();
        for (ProcessRecord r : occupiedSlots()) usingPs.add(r.bpid);
        for (ActivityManager.RunningAppProcessInfo runningAppProcess : runningAppProcesses) {
            int i = parseBPid(runningAppProcess.processName);
            usingPs.add(i);
        }
        for (int i = 0; i < ProxyManifest.FREE_COUNT; i++) {
            if (usingPs.contains(i)) {
                continue;
            }
            return i;
        }
        return -1;
    }

    public void restartAppProcess(String packageName, String processName, int userId) {
        int callingPid = Binder.getCallingPid();
        if ("com.google.android.gms".equals(packageName)) {
            if (findProcessByPid(callingPid) != null) return;
            int slot = parseBPid(getProcessName(BlackBoxCore.getContext(), callingPid));
            if (slot >= 0) startGms(processName,userId,slot,callingPid,() -> findProcessByPid(callingPid) == null);
            return;
        }
        synchronized (mProcessLock) {
            if (findProcessByPid(callingPid) == null) {
                int slot = parseBPid(getProcessName(BlackBoxCore.getContext(), callingPid));
                startProcessLocked(packageName, processName, userId, slot, callingPid);
            }
        }
    }

    private int parseBPid(String stubProcessName) {
        String prefix;
        if (stubProcessName == null) {
            return -1;
        } else {
            prefix = BlackBoxCore.getHostPkg() + ":p";
        }
        if (stubProcessName.startsWith(prefix)) {
            try {
                return Integer.parseInt(stubProcessName.substring(prefix.length()));
            } catch (NumberFormatException e) {
                
            }
        }
        return -1;
    }

    // Process labels start at P1 again when the service is recreated.
    private static final class ExitEpoch {
        static final String value = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private boolean initAppProcessL(ProcessRecord record) {
        Log.d(TAG, "initProcess: " + record.processName);
        AppConfig appConfig = record.getClientConfig();
        Bundle bundle = new Bundle();
        bundle.putParcelable(AppConfig.KEY, appConfig);
        bundle.putInt("_ms_process_number", record.diagnosticNumber);
        bundle.putString("_ms_trace_label", NotificationChecks.profileLabel(record.userId));
        try { bundle.putString("_ms_exit_epoch", ExitEpoch.value); }
        catch (RuntimeException | LinkageError ignored) { }
        Bundle init = ProviderCall.callSafely(record.getProviderAuthority(), "_Black_|_init_process_", null, bundle);
        if (init == null) return false;
        IBinder appThread = BundleCompat.getBinder(init, "_Black_|_client_");
        record.launchLife = BundleCompat.getBinder(init, "_ms_launch_life");
        if (appThread == null || !appThread.isBinderAlive()) {
            return false;
        }
        // Resolve the host process before publishing the thread or opening
        // initLock. Never take a PID from guest data. Retry once after attach
        // if Android's process snapshot has not caught up yet.
        record.pid = getPid(BlackBoxCore.getContext(), ProxyManifest.getProcessName(record.bpid));
        return attachClientL(record, appThread);
    }

    private boolean attachClientL(final ProcessRecord app, final IBinder appThread) {
        IBActivityThread activityThread = IBActivityThread.Stub.asInterface(appThread);
        if (activityThread == null) {
            app.kill(NotificationChecks.Event.container_kill_attach);
            return false;
        }
        try {
            appThread.linkToDeath(new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    Log.d(TAG, "App Died: " + app.processName);
                    // Binder has already unlinked this recipient.
                    onProcessDie(app);
                }
            }, 0);
        } catch (RemoteException e) {
            return false;
        }
        app.bActivityThread = activityThread;
        try {
            app.appThread = ApplicationThreadCompat.asInterface(activityThread.getActivityThread());
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        app.initLock.open();
        return appThread.isBinderAlive();
    }

    private void onNotificationProcessExit(ProcessRecord record) {
        if (MuseProcesses.PKG.equals(record.getPackageName())) {
            NotificationChecks.record(NotificationChecks.Event.process_ended,record.userId);
            return;
        }
        // A short-lived registration worker has no authority over all rows
        // in this profile. Explicit cancel, stop and uninstall still clear them.
        if ("com.google.android.gms".equals(record.getPackageName())) return;
        BNotificationManagerService.get().deletePackageNotification(record.getPackageName(), record.userId);
    }

    private static NotificationChecks.Event gmsClass(boolean started, String name) {
        String suffix = "com.google.android.gms".equals(name) ? "main" :
                "com.google.android.gms:persistent".equals(name) ? "persistent" : "other";
        return NotificationChecks.Event.valueOf("gms_" + (started ? "started_" : "ended_") + suffix);
    }

    public void onProcessDie(ProcessRecord record) {
        synchronized (mProcessLock) {
            // Death can arrive after a replacement has claimed a slot. Never
            // signal the old pid, or remove another profile's mapping.
            int key = BUserHandle.getUid(record.userId, record.buid);
            boolean current;
            synchronized (mProcessMap) {
                current = MuseProcesses.removeExact(mProcessMap, key, record);
            }
            boolean tracked = mPidsSelfLocked.remove(record);
            if ((current || tracked) && mPidsSelfLocked.stream().noneMatch(p -> p.bpid == record.bpid))
                removeProc(record);
            if (!current) return;
            if ("com.google.android.gms".equals(record.getPackageName())) {
                NotificationChecks.process(NotificationChecks.Event.gms_ended,record.userId,record.diagnosticNumber);
                NotificationChecks.process(gmsClass(false, record.processName),record.userId,record.diagnosticNumber);
                try { ExitDiagnostics.providerEnded(record); } catch (RuntimeException | LinkageError ignored) {}
            }
            onNotificationProcessExit(record);
            if (SpaceTrace.shortcuts() && MuseProcesses.isMain(record,record.userId)) {
                Log.i("MuseAudit", "event=keep_process_died");
                try { ExitDiagnostics.ended(record); } catch (RuntimeException | LinkageError ignored) {}
            }
        }
    }

    public ProcessRecord findProcessRecord(String packageName, String processName, int userId) {
        synchronized (mProcessMap) {
            int appId = BPackageManagerService.get().getAppId(packageName);
            int buid = BUserHandle.getUid(userId, appId);
            Map<String, ProcessRecord> processRecordMap = mProcessMap.get(buid);
            if (processRecordMap == null)
                return null;
            return processRecordMap.get(processName);
        }
    }

    // Any live process record for a package+user, preferring a
    // non-persistent process (the registration worker) over :persistent,
    // which already has its own lease. Used only as a lease-trigger
    // fallback when the resolved process name has no live record.
    public ProcessRecord findAnyProcessRecord(String packageName, int userId) {
        synchronized (mPidsSelfLocked) {
            ProcessRecord fallback = null;
            for (ProcessRecord p : mPidsSelfLocked) {
                if (p.userId != userId || !packageName.equals(p.getPackageName())
                        || p.bActivityThread == null
                        || !p.bActivityThread.asBinder().isBinderAlive()) continue;
                if (p.processName != null && !p.processName.endsWith(":persistent")) return p;
                if (fallback == null) fallback = p;
            }
            return fallback;
        }
    }

    public void killAllByPackageName(String packageName) {
        synchronized (mProcessLock) {
            cancelStarts(packageName, -1);
            synchronized (mPidsSelfLocked) {
                List<ProcessRecord> tmp = new ArrayList<>(mPidsSelfLocked);
                int appId = BPackageManagerService.get().getAppId(packageName);
                for (ProcessRecord processRecord : mPidsSelfLocked) {
                    int appId1 = BUserHandle.getAppId(processRecord.buid);
                    if (appId == appId1 && packageName.equals(processRecord.getPackageName())) {
                        synchronized (mProcessMap) {
                            MuseProcesses.removeExact(mProcessMap,
                                    BUserHandle.getUid(processRecord.userId, appId1), processRecord);
                        }
                        tmp.remove(processRecord);
                        processRecord.kill(NotificationChecks.Event.container_kill_package);
                    }
                }
                mPidsSelfLocked.clear();
                mPidsSelfLocked.addAll(tmp);
            }
        }
    }

    public void killPackageAsUser(String packageName, int userId) {
        synchronized (mProcessLock) {
            cancelStarts(packageName, userId);
            int buid = BUserHandle.getUid(userId, BPackageManagerService.get().getAppId(packageName));
            Map<String, ProcessRecord> process;
            synchronized (mProcessMap) {
                process = mProcessMap.remove(buid);
            }
            if (process == null) return;
            for (ProcessRecord value : process.values()) {
                value.kill(NotificationChecks.Event.container_kill_profile);
                mPidsSelfLocked.remove(value);
            }
        }
    }

    public List<ProcessRecord> getPackageProcessAsUser(String packageName, int userId) {
        synchronized (mProcessMap) {
            int buid = BUserHandle.getUid(userId, BPackageManagerService.get().getAppId(packageName));
            Map<String, ProcessRecord> process = mProcessMap.get(buid);
            if (process == null)
                return new ArrayList<>();
            return new ArrayList<>(process.values());
        }
    }

    public int getBUidByPidOrPackageName(int pid, String packageName) {
        ProcessRecord callingProcess = findProcessByPid(pid);
        if (callingProcess == null) {
            return BPackageManagerService.get().getAppId(packageName);
        }
        return BUserHandle.getAppId(callingProcess.buid);
    }

    public int getUserIdByCallingPid(int callingPid) {
        ProcessRecord callingProcess = findProcessByPid(callingPid);
        if (callingProcess == null) {
            return 0;
        }
        return callingProcess.userId;
    }

    boolean prepareTokenProcess(ProcessRecord main, String name) {
        int user = main.userId;
        int caller = Binder.getCallingPid();
        ProcessRecord target = startGms(name,user,-1,caller,() ->
                main.pid > 0 && main.pid == caller && ownsMuse(main,user) &&
                DaemonService.holds(main) && PushReceiver.providerForCaller(user));
        return PushReceiver.alive(target) && target.userId == user &&
                "com.google.android.gms".equals(target.getPackageName()) && name.equals(target.processName);
    }

    boolean preparePushProcess(ProcessRecord sender, ProcessRecord main, String name) {
        synchronized (mProcessLock) {
            String pkg = MuseProcesses.PKG;
            int user = main.userId;
            if (sender.pid <= 0 || sender.pid != Binder.getCallingPid() || sender.userId != user ||
                    findProcessRecord(sender.getPackageName(),sender.processName,user) != sender ||
                    !PushReceiver.alive(sender) || !ownsMuse(main,user) || !DaemonService.holds(main)) return false;
            ProcessRecord target = startProcessLocked(pkg,name,user,-1,sender.pid);
            return PushReceiver.alive(target) && target.userId == user &&
                    pkg.equals(target.getPackageName()) && name.equals(target.processName);
        }
    }

    // Diagnostic daemon only. Never initialize an existing record via provider or app-thread IPC.
    MuseProcesses.Target prepareMuse(int user, String scope) {
        synchronized (mProcessLock) {
            if (!SpaceTrace.shortcuts() || !MuseProcesses.installed(user, scope)) return null;
            String pkg = MuseProcesses.PKG;
            ProcessRecord old = findProcessRecord(pkg, pkg, user);
            if (old != null) {
                return scope.equals(old.museOwner) && ownsMuse(old, user) ? new MuseProcesses.Target(old, false) : null;
            }
            int slot = MuseProcesses.vacant(user, occupiedSlots(), MuseProcesses.snapshot());
            if (slot < 0 || !MuseProcesses.installed(user, scope)) return null;
            Log.i("MuseAudit", "event=keep_cold_start");
            ProcessRecord fresh = startProcessLocked(pkg, pkg, user, slot, -1);
            return fresh != null && scope.equals(fresh.museOwner) && fresh.bpid == slot && ownsMuse(fresh, user)
                    ? new MuseProcesses.Target(fresh, true) : null;
        }
    }

    boolean ownsMuse(ProcessRecord record, int user) {
        synchronized (mProcessLock) {
            String pkg = MuseProcesses.PKG;
            return record != null && findProcessRecord(pkg, pkg, user) == record
                    && MuseProcesses.matches(record, user, mPidsSelfLocked, MuseProcesses.snapshot());
        }
    }

    // Do not authorize a recovery if a proxy process has been reassigned to another guest.
    boolean canRecoverMuse(int userId, int bpid) {
        synchronized (mProcessLock) {
            if (slotReserved(bpid)) return false;
            for (ProcessRecord p : mPidsSelfLocked) {
                boolean same = userId == p.userId && "com.facebook.aura".equals(p.getPackageName())
                        && "com.facebook.aura".equals(p.processName);
                if (same != (p.bpid == bpid)) return false;
            }
            return true;
        }
    }

    public ProcessRecord findProcessByPid(int pid) {
        synchronized (mPidsSelfLocked) {
            if (pid <= 0) return null;
            ProcessRecord match = null;
            for (ProcessRecord p : mPidsSelfLocked) {
                if (p.pid != pid || p.bActivityThread == null || !p.bActivityThread.asBinder().isBinderAlive())
                    continue;
                if (match != null && match != p) return null;
                match = p;
            }
            return match;
        }
    }

    private static String getProcessName(Context context, int pid) {
        String processName = null;
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        for (ActivityManager.RunningAppProcessInfo info : am.getRunningAppProcesses()) {
            if (info.pid == pid) {
                processName = info.processName;
                break;
            }
        }
        if (processName == null) {
            throw new RuntimeException("processName = null");
        }
        return processName;
    }

    public static int getPid(Context context, String processName) {
        try {
            ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> runningAppProcesses = manager.getRunningAppProcesses();
            for (ActivityManager.RunningAppProcessInfo runningAppProcess : runningAppProcesses) {
                if (runningAppProcess.processName.equals(processName)) {
                    return runningAppProcess.pid;
                }
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return -1;
    }

    private static void createProc(ProcessRecord record) {
        File cmdline = new File(BEnvironment.getProcDir(record.bpid), "cmdline");
        try {
            FileUtils.writeToFile(record.processName.getBytes(), cmdline);
        } catch (IOException ignored) {
        }
    }

    private static void removeProc(ProcessRecord record) {
        FileUtils.deleteDir(BEnvironment.getProcDir(record.bpid));
    }

    @Override
    public void systemReady() {
        FileUtils.deleteDir(BEnvironment.getProcDir());
    }
}
