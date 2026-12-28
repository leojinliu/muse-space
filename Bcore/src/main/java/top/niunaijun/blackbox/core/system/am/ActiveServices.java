package top.niunaijun.blackbox.core.system.am;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.IEmpty;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyServiceRecord;


@SuppressLint("NewApi")
public class ActiveServices {
    public static final String TAG = "ActiveServices";

    private final Map<Intent.FilterComparison, RunningServiceRecord> mRunningServiceRecords = new HashMap<>();
    private final Map<IBinder, RunningServiceRecord> mRunningTokens = new HashMap<>();
    private final Map<IBinder, ConnectedServiceRecord> mConnectedServices = new HashMap<>();

    public void startService(Intent intent, String resolvedType, boolean requireForeground, int userId) {
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        if (resolveInfo == null)
            return;

        ServiceInfo serviceInfo = resolveInfo.serviceInfo;
        if (top.niunaijun.blackbox.core.GmsCore.isBlockedGmsBloatService(serviceInfo.packageName, serviceInfo.name)) {
            Log.d(TAG, "Skipping non-essential GMS background service: " + serviceInfo.name);
            return;
        }
        ProcessRecord processRecord = BProcessManagerService.get().startProcessLocked(serviceInfo.packageName, serviceInfo.processName, userId, -1, Binder.getCallingPid());
        if (processRecord == null) {
            throw new RuntimeException("Unable to create " + serviceInfo.name);
        }
        final Intent stubServiceIntent;
        synchronized (mRunningServiceRecords) {
            RunningServiceRecord runningServiceRecord = getOrCreateRunningServiceRecord(intent);
            runningServiceRecord.mServiceInfo = serviceInfo;
            runningServiceRecord.getAndIncrementStartId();
            stubServiceIntent = createStubServiceIntent(intent, serviceInfo, processRecord, runningServiceRecord);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    BlackBoxCore.getContext().startService(stubServiceIntent);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }).start();
    }

    public int stopService(Intent intent, String resolvedType, int userId) {

        synchronized (mRunningServiceRecords) {
            RunningServiceRecord runningServiceRecord = findRunningServiceRecord(intent);
            if (runningServiceRecord == null) {
                return 0;
            }
            if (runningServiceRecord.mBindCount.get() > 0) {
                Log.d(TAG, "There are also connections");
                return 0;
            }
            runningServiceRecord.mStartId.set(0);
            ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
            if (resolveInfo == null)
                return 0;
            ServiceInfo serviceInfo = resolveInfo.serviceInfo;
            ProcessRecord processRecord = BProcessManagerService.get().startProcessLocked(serviceInfo.packageName, serviceInfo.processName, userId, -1, Binder.getCallingPid());
            if (processRecord == null) {
                return 0;
            }
            try {
                processRecord.bActivityThread.stopService(intent);
            } catch (RemoteException ignored) {
            }
        }
        return 0;
    }

    public Intent bindService(Intent intent, final IBinder binder, String resolvedType, int userId) {
        // 1.3.63 gate probes: the 1.3.62 device log showed bind_register on
        // the client but no reg_lease_* at all, so every gate on this path
        // records an enum (deduped per profile) instead of failing silently.
        boolean knownAction = NotificationChecks.knownRegistrationAction(intent.getAction());
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        if (resolveInfo == null) {
            if (knownAction)
                NotificationChecks.record(NotificationChecks.Event.reg_gate_bind_unresolved, userId);
            return intent;
        }
        ServiceInfo serviceInfo = resolveInfo.serviceInfo;
        boolean targetGms = "com.google.android.gms".equals(serviceInfo.packageName);
        if (knownAction || targetGms) {
            // 1.3.64: unknown_gms alone could not say whether the action
            // was stripped to null on the way here or was a different
            // action altogether; record the category (enum only).
            NotificationChecks.record(knownAction
                    ? (targetGms ? NotificationChecks.Event.reg_gate_bind_known_gms
                            : NotificationChecks.Event.reg_gate_bind_known_other)
                    : intent.getAction() == null
                            ? NotificationChecks.Event.reg_gate_bind_null_gms
                            : NotificationChecks.Event.reg_gate_bind_other_gms, userId);
            String name = serviceInfo.processName;
            NotificationChecks.record(name == null ? NotificationChecks.Event.reg_gate_name_null
                    : "com.google.android.gms".equals(name) ? NotificationChecks.Event.reg_gate_name_main
                    : "com.google.android.gms:persistent".equals(name)
                            ? NotificationChecks.Event.reg_gate_name_persistent
                            : NotificationChecks.Event.reg_gate_name_other, userId);
        }
        // 1.3.70: run the GMS registration service inside the long-lived
        // :persistent slot instead of a fresh main-process slot. On
        // device (.64-.68 logs) the fresh slot died by SIGKILL ~130ms
        // after bind every round -- BIND_IMPORTANT lease, started hold,
        // foreground-service hold, AMS kill interception and the
        // FLAG_PERSISTENT copy all failed to keep it, and .68 proved the
        // death is not unbind-triggered (grace never entered, bind still
        // open). The :persistent process is already leased and stays
        // alive for MCS, so pointing the stub intent at its slot lets
        // createService instantiate the registration service there; no
        // process record is renamed and persistent keeps its own name,
        // lease and duties. Only the registration bind is remapped;
        // every other GMS service keeps its declared process. If the
        // persistent slot cannot start, fall back to the declared main
        // process so the bind behaves exactly as before.
        boolean registration = NotificationChecks.registration(
                intent.getAction(), serviceInfo.packageName);
        String bindProcessName = serviceInfo.processName;
        ProcessRecord processRecord = null;
        if (registration && "com.google.android.gms".equals(bindProcessName)) {
            String persistent = "com.google.android.gms:persistent";
            ProcessRecord slot = BProcessManagerService.get().startProcessLocked(
                    serviceInfo.packageName, persistent, userId, -1, Binder.getCallingPid());
            if (slot != null && slot.bActivityThread != null
                    && slot.bActivityThread.asBinder().isBinderAlive()) {
                processRecord = slot;
                bindProcessName = persistent;
                NotificationChecks.process(NotificationChecks.Event.reg_remap_persistent,
                        userId, slot.diagnosticNumber);
                // 1.3.71: open the 120s name window for this user.
                top.niunaijun.blackbox.core.system.notification.RegNameWindow.open(userId);
                NotificationChecks.record(
                        NotificationChecks.Event.reg_name_window_open, userId);
            } else {
                NotificationChecks.record(
                        NotificationChecks.Event.reg_remap_fallback_main, userId);
            }
        }
        if (processRecord == null) {
            processRecord = BProcessManagerService.get().startProcessLocked(
                    serviceInfo.packageName,
                    serviceInfo.processName,
                    userId,
                    -1, Binder.getCallingPid());
        }

        if (processRecord == null) {
            if (knownAction)
                NotificationChecks.record(NotificationChecks.Event.reg_gate_bind_no_process, userId);
            throw new RuntimeException("Unable to create " + serviceInfo.name);
        }

        // Hold the resolved GMS registration process from the server
        // until its async reply lands (see NotificationKeeper). After a
        // remap this leases the persistent slot under its own name.
        if (registration)
            top.niunaijun.blackbox.core.system.DaemonService.registrationBind(
                    userId, bindProcessName, processRecord);

        RunningServiceRecord runningServiceRecord;
        synchronized (mRunningServiceRecords) {
            runningServiceRecord = getOrCreateRunningServiceRecord(intent);
            runningServiceRecord.mServiceInfo = serviceInfo;

            if (binder != null) {
                ConnectedServiceRecord connectedService = mConnectedServices.get(binder);
                boolean isBound = false;
                if (connectedService != null) {
                    isBound = true;
                } else {
                    connectedService = new ConnectedServiceRecord();
                    try {
                        binder.linkToDeath(new IBinder.DeathRecipient() {
                            @Override
                            public void binderDied() {
                                binder.unlinkToDeath(this, 0);
                                unbindService(binder, userId);
                            }
                        }, 0);
                    } catch (RemoteException e) {
                        e.printStackTrace();
                    }
                    connectedService.mIBinder = binder;
                    connectedService.mIntent = intent;
                    mConnectedServices.put(binder, connectedService);
                }

                if (!isBound) {
                    runningServiceRecord.incrementBindCountAndGet();
                }
                runningServiceRecord.mConnectedServiceRecord = connectedService;
            }
        }
        return createStubServiceIntent(intent, serviceInfo, processRecord, runningServiceRecord);
    }

    public void unbindService(IBinder binder, int userId) {
        synchronized (mRunningServiceRecords) {
            ConnectedServiceRecord connectedService = mConnectedServices.remove(binder);
            if (connectedService == null) return;
            RunningServiceRecord running = findRunningServiceRecord(connectedService.mIntent);
            if (running == null) return;
            if (running.mConnectedServiceRecord == connectedService) running.mConnectedServiceRecord = null;
            running.decrementBindCountAndGet();
        }
    }

    public void stopServiceToken(ComponentName className, IBinder token, int userId) {
        RunningServiceRecord runningServiceByToken = findRunningServiceByToken(token);
        if (runningServiceByToken != null) {
            stopService(runningServiceByToken.mIntent, null, userId);
        }
    }

    public void onStartCommand(Intent proxyIntent, int userId) {
    }

    public void onServiceDestroy(Intent proxyIntent, int userId) {
        if (proxyIntent == null)
            return;
        ProxyServiceRecord proxyServiceRecord = ProxyServiceRecord.create(proxyIntent);
        if (proxyServiceRecord.mServiceIntent != null) {
            proxyIntent = proxyServiceRecord.mServiceIntent;
        }
        synchronized (mRunningServiceRecords) {
            RunningServiceRecord current = findRunningServiceRecord(proxyIntent);
            if (current == null || current.mBindCount.get() > 0 || current.mStartId.get() > 0) return;
            if (proxyServiceRecord.mToken != null && proxyServiceRecord.mToken != current) return;
            mRunningServiceRecords.remove(new Intent.FilterComparison(proxyIntent));
            mRunningTokens.remove(current);
        }
    }

    public UnbindRecord onServiceUnbind(Intent proxyIntent, int userId) throws RemoteException {
        if (proxyIntent == null)
            return null;
        ProxyServiceRecord proxyServiceRecord = ProxyServiceRecord.create(proxyIntent);
        if (proxyServiceRecord.mServiceIntent == null) return null;
        synchronized (mRunningServiceRecords) {
            RunningServiceRecord running = findRunningServiceRecord(proxyServiceRecord.mServiceIntent);
            if (running == null || proxyServiceRecord.mToken != running) return null;
            UnbindRecord record = new UnbindRecord();
            record.setComponentName(proxyServiceRecord.mServiceIntent.getComponent());
            record.setBindCount(running.mBindCount.get());
            record.setStartId(running.mStartId.get());
            return record;
        }
    }

    private Intent createStubServiceIntent(Intent targetIntent, ServiceInfo serviceInfo, ProcessRecord processRecord, RunningServiceRecord runningServiceRecord) {
        Intent stub = new Intent();
        ComponentName stubComp = new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyService(processRecord.bpid));
        stub.setComponent(stubComp);
        stub.setAction(UUID.randomUUID().toString());
        ProxyServiceRecord.saveStub(stub, targetIntent, serviceInfo, runningServiceRecord, processRecord.userId, runningServiceRecord.mStartId.get());
        return stub;
    }

    private RunningServiceRecord getOrCreateRunningServiceRecord(Intent intent) {
        RunningServiceRecord runningServiceRecord = findRunningServiceRecord(intent);
        if (runningServiceRecord == null) {
            runningServiceRecord = new RunningServiceRecord();
            runningServiceRecord.mIntent = intent;
            mRunningServiceRecords.put(new Intent.FilterComparison(intent), runningServiceRecord);
            mRunningTokens.put(runningServiceRecord, runningServiceRecord);
        }
        return runningServiceRecord;
    }

    private RunningServiceRecord findRunningServiceRecord(Intent intent) {
        return mRunningServiceRecords.get(new Intent.FilterComparison(intent));
    }

    private RunningServiceRecord findRunningServiceByToken(IBinder token) {
        return mRunningTokens.get(token);
    }

    public RunningServiceInfo getRunningServiceInfo(String callerPackage, int userId) {
        ActivityManager manager = (ActivityManager)
                BlackBoxCore.getContext().getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningServiceInfo> runningServices = manager.getRunningServices(Integer.MAX_VALUE);
        Map<Integer, ActivityManager.RunningServiceInfo> serviceInfoMap = new HashMap<>();
        for (ActivityManager.RunningServiceInfo runningService : runningServices) {
            serviceInfoMap.put(runningService.pid, runningService);
        }

        RunningServiceInfo info = new RunningServiceInfo();
        for (RunningServiceRecord value : mRunningServiceRecords.values()) {
            ServiceInfo serviceInfo = value.mServiceInfo;
            ProcessRecord processRecord = BProcessManagerService.get().findProcessRecord(callerPackage, serviceInfo.processName, userId);
            if (processRecord == null)
                continue;
            ActivityManager.RunningServiceInfo runningServiceInfo = serviceInfoMap.get(processRecord.pid);
            if (runningServiceInfo != null) {
                runningServiceInfo.process = processRecord.processName;
                runningServiceInfo.service = new ComponentName(serviceInfo.packageName, serviceInfo.name);
                info.mRunningServiceInfoList.add(runningServiceInfo);
            }
        }
        return info;
    }

    public IBinder peekService(Intent intent, String resolvedType, int userId) {
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        if (resolveInfo == null)
            return null;
        ProcessRecord processRecord =
                BProcessManagerService.get().findProcessRecord(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.processName, userId);
        if (processRecord == null)
            return null;
        try {
            return processRecord.bActivityThread.peekService(intent);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return null;
    }

    private ResolveInfo resolveService(Intent intent, String resolvedType, int userId) {
        return BPackageManagerService.get().resolveService(intent, 0, resolvedType, userId);
    }

    public static class RunningServiceRecord extends IEmpty.Stub {
        
        // Zero means bound-only. startService increments before creating its stub.
        private final AtomicInteger mStartId = new AtomicInteger(0);
        private final AtomicInteger mBindCount = new AtomicInteger(0);
        
        private ConnectedServiceRecord mConnectedServiceRecord;

        private ServiceInfo mServiceInfo;
        private Intent mIntent;

        public int getAndIncrementStartId() {
            return mStartId.getAndIncrement();
        }

        public int decrementBindCountAndGet() {
            return mBindCount.decrementAndGet();
        }

        public int incrementBindCountAndGet() {
            return mBindCount.incrementAndGet();
        }
    }

    public static class ConnectedServiceRecord {
        private IBinder mIBinder;
        private Intent mIntent;
    }
}
