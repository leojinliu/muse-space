package top.niunaijun.blackbox.core.system.am;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.ISystemService;

import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.core.system.PushReceiver;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Event;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.entity.am.PendingResultData;
import top.niunaijun.blackbox.entity.am.ReceiverData;
import top.niunaijun.blackbox.entity.am.RunningAppProcessInfo;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.utils.Slog;

import static android.content.pm.PackageManager.GET_META_DATA;


public class BActivityManagerService extends IBActivityManagerService.Stub implements ISystemService {
    public static final String TAG = "BActivityManagerService";
    private static final BActivityManagerService sService = new BActivityManagerService();
    private final Map<Integer, UserSpace> mUserSpace = new HashMap<>();
    private final BPackageManagerService mPms = BPackageManagerService.get();
    private final BroadcastManager mBroadcastManager;

    public static BActivityManagerService get() {
        return sService;
    }

    // One observer for each freshly created proxy record. Nothing persists across death.
    private final Map<ActivityRecord, IBinder> dualObservers = new java.util.WeakHashMap<>();

    private boolean dualEnabled() {
        return android.os.Build.VERSION.SDK_INT >= 29
                && Binder.getCallingUid() == BlackBoxCore.getHostUid()
                && top.niunaijun.blackbox.SpaceTrace.shortcuts();
    }

    @Override
    public Intent prepareDualTask(int userId, IBinder observer) throws RemoteException {
        return prepareSpaceTask(userId, observer, null);
    }

    @Override
    public Intent prepareSpaceTask(int userId, IBinder observer, Bundle lifetime) throws RemoteException {
        if (!dualEnabled() || userId < 0 || observer == null || !observer.isBinderAlive()) return null;
        final String pkg = "com.facebook.aura";
        if (!mPms.isInstalled(pkg, userId)) return null;
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        List<ResolveInfo> hits = mPms.queryIntentActivities(launcher, 0, null, userId);
        android.content.pm.ActivityInfo info = DualLaunch.select(hits);
        if (info == null) {
            android.util.Log.i("MuseDual", "event=unsupported_launcher");
            return null;
        }
        launcher.setClassName(pkg, info.name);
        ActivityStack stack = getOrCreateSpaceLocked(userId).mStack;
        synchronized (stack) {
            ActivityRecord record = stack.newActivityRecord(launcher, info, null, userId);
            Intent shadow = stack.startDualActivityProcess(userId, launcher, info, record, lifetime);
            synchronized (dualObservers) { dualObservers.put(record, observer); }
            return DualLaunch.document(shadow);
        }
    }

    @Override
    public IBinder claimDualTask(int taskId, IBinder key) {
        if (!dualEnabled() || !(key instanceof ActivityRecord)) return null;
        ProcessRecord process = BProcessManagerService.get().findProcessByPid(Binder.getCallingPid());
        ActivityRecord r = (ActivityRecord) key;
        if (process == null || r.processRecord != process || r.userId != process.userId
                || r.task == null || r.task.id != taskId || r.task.userId != r.userId || r.finished) return null;
        IBinder observer;
        synchronized (dualObservers) { observer = dualObservers.remove(r); }
        if (observer != null && observer.isBinderAlive()) {
            getOrCreateSpaceLocked(r.userId).mStack.noteDualClaim(r);
            top.niunaijun.blackbox.core.system.notification.NotificationChecks.process(
                    top.niunaijun.blackbox.core.system.notification.NotificationChecks.Event.space_claim,
                    r.userId,process.diagnosticNumber);
        }
        return observer;
    }

    private final top.niunaijun.blackbox.DualRelay dualRelay = new top.niunaijun.blackbox.DualRelay();

    private boolean dualManager() {
        return dualEnabled() && BProcessManagerService.get().findProcessByPid(Binder.getCallingPid()) == null;
    }

    @Override
    public boolean setDualLink(int slot, int userId, String icon, Bundle link) {
        return dualManager() && dualRelay.set(slot, userId, icon, link);
    }

    @Override
    public Bundle getDualLink(int slot, int userId, String icon) {
        if (!dualManager()) return null;
        // A lookup must never start a new guest.
        final String pkg = "com.facebook.aura";
        ProcessRecord app = BProcessManagerService.get().findProcessRecord(pkg, pkg, userId);
        if (app == null || app.userId != userId || !pkg.equals(app.getPackageName())
                || app.bActivityThread == null || !app.bActivityThread.asBinder().isBinderAlive()) return null;
        return dualRelay.get(slot, userId, icon);
    }

    // Private lookup only. Never allocate a process, create a task or hand out a
    // generic thread Binder. The guest replies directly to a fresh one-shot mailbox.
    @Override
    public Bundle locateSpaceRoot(int userId, int task, String life, byte[] document, IBinder reply)
            throws RemoteException {
        if (!dualManager() || android.os.Build.VERSION.SDK_INT < 34 || userId < 0 || task < 0 ||
                life == null || life.length() != 36 || document == null || document.length != 32 ||
                reply == null || !reply.isBinderAlive()) return null;
        final String pkg = "com.facebook.aura";
        ProcessRecord app = BProcessManagerService.get().findProcessRecord(pkg, pkg, userId);
        if (app == null || app.userId != userId || !pkg.equals(app.getPackageName()) ||
                app.bpid < 0 || app.bActivityThread == null) return null;
        Bundle proxies = new Bundle();
        proxies.putParcelable("normal", new ComponentName(BlackBoxCore.getHostPkg(),
                top.niunaijun.blackbox.proxy.ProxyManifest.getProxyActivity(app.bpid)));
        proxies.putParcelable("transparent", new ComponentName(BlackBoxCore.getHostPkg(),
                top.niunaijun.blackbox.proxy.ProxyManifest.TransparentProxyActivity(app.bpid)));
        app.bActivityThread.locateSpaceRoot(app, userId, task, life, document, reply);
        return proxies;
    }

    @Override
    public int dualKeepAlive(int userId, String scope, int operation) {
        if (!dualManager() || userId < 0) return top.niunaijun.blackbox.DualPause.REJECTED;
        return top.niunaijun.blackbox.core.system.DaemonService.control(userId, scope, operation, dualRelay);
    }

    public BActivityManagerService() {
        mBroadcastManager = BroadcastManager.startSystem(this, mPms);
    }

    // A registration reply or NEW_TOKEN reaching the server releases the
    // registration-process lease. Action only; extras are never read.
    private static void registrationReplyIf(Intent intent, int userId) {
        if (intent == null) return;
        String action = intent.getAction();
        if ("com.google.android.c2dm.intent.REGISTRATION".equals(action) ||
                "com.google.firebase.messaging.NEW_TOKEN".equals(action))
            top.niunaijun.blackbox.core.system.DaemonService.registrationReply(userId);
    }

    @Override
    public void onGuestBackground() {
        ProcessRecord process = BProcessManagerService.get().findProcessByPid(Binder.getCallingPid());
        if (process != null)
            top.niunaijun.blackbox.core.system.DaemonService.onGuestBackground(process);
    }

    @Override
    public void onRegistrationBind(int userId, String processName) {
        ProcessRecord caller = BProcessManagerService.get().findProcessByPid(Binder.getCallingPid());
        top.niunaijun.blackbox.core.system.DaemonService.registrationBindClient(
                caller, userId, processName);
    }

    @Override
    public ComponentName startService(Intent intent, String resolvedType, boolean requireForeground, int userId) {
        registrationReplyIf(intent, userId);
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mActiveServices) {
            userSpace.mActiveServices.startService(intent, resolvedType, requireForeground, userId);
        }
        return null;
    }

    @Override
    public IBinder acquireContentProviderClient(ProviderInfo providerInfo) throws RemoteException {
        int callingPid = Binder.getCallingPid();
        ProcessRecord processRecord = BProcessManagerService.get().startProcessLocked(providerInfo.packageName,
                providerInfo.processName,
                BProcessManagerService.get().getUserIdByCallingPid(callingPid),
                -1,
                Binder.getCallingPid());
        if (processRecord == null) {
            throw new RuntimeException("Unable to create process " + providerInfo.name);
        }
        try {
            return processRecord.bActivityThread.acquireContentProviderClient(providerInfo);
        } catch (Throwable t) {
            t.printStackTrace();
            return null;
        }
    }

    @Override
    public Intent sendBroadcast(Intent intent, String resolvedType, int userId) throws RemoteException {
        registrationReplyIf(intent, userId);
        List<ResolveInfo> resolves = BPackageManagerService.get().queryBroadcastReceivers(intent, GET_META_DATA, resolvedType, userId);


        PushReceiver.prepare(intent,resolves,userId);
        for (ResolveInfo resolve : resolves) {
            ProcessRecord processRecord = BProcessManagerService.get().findProcessRecord(resolve.activityInfo.packageName, resolve.activityInfo.processName, userId);
            if (processRecord == null) {
                continue;
            }
            // During GMS startup its main thread can be waiting here for
            // sendBroadcast to return. A synchronous bind back to that same
            // PID can wait on the blocked main looper. Actual delivery still
            // checks isInit() in BActivityThread.scheduleReceiver.
            if ("com.google.android.gms".equals(resolve.activityInfo.packageName) &&
                    processRecord.pid > 0 && processRecord.pid == Binder.getCallingPid()) {
                continue;
            }
            try {
                processRecord.bActivityThread.bindApplication();
            } catch (RemoteException e) {
                e.printStackTrace();
            }
        }
        Intent shadow = new Intent();
        shadow.setPackage(BlackBoxCore.getHostPkg());
        shadow.setComponent(null);
        shadow.setAction(intent.getAction());
        return shadow;
    }

    @Override
    public IBinder peekService(Intent intent, String resolvedType, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mActiveServices) {
            return userSpace.mActiveServices.peekService(intent, resolvedType, userId);
        }
    }

    @Override
    public void onActivityCreated(int taskId, IBinder token, IBinder activityRecord) throws RemoteException {
        int callingPid = Binder.getCallingPid();
        ProcessRecord process = BProcessManagerService.get().findProcessByPid(callingPid);
        if (process == null) {
            return;
        }
        ActivityRecord record = (ActivityRecord) activityRecord;
        UserSpace userSpace = getOrCreateSpaceLocked(process.userId);
        synchronized (userSpace.mStack) {
            userSpace.mStack.onActivityCreated(process, taskId, token, record);
        }
    }

    @Override
    public void onActivityResumed(IBinder token) throws RemoteException {
        int callingPid = Binder.getCallingPid();
        ProcessRecord process = BProcessManagerService.get().findProcessByPid(callingPid);
        if (process == null) {
            return;
        }
        UserSpace userSpace = getOrCreateSpaceLocked(process.userId);
        boolean current;
        synchronized (userSpace.mStack) {
            current = userSpace.mStack.onActivityResumed(process.userId, token, process);
        }
        if (current && token != null) top.niunaijun.blackbox.core.system.DaemonService.onGuestResume(process);
    }

    @Override
    public void onActivityDestroyed(IBinder token) throws RemoteException {
        int callingPid = Binder.getCallingPid();
        ProcessRecord process = BProcessManagerService.get().findProcessByPid(callingPid);
        if (process == null) {
            return;
        }
        UserSpace userSpace = getOrCreateSpaceLocked(process.userId);
        synchronized (userSpace.mStack) {
            userSpace.mStack.onActivityDestroyed(process.userId, token);
        }
    }

    @Override
    public void onFinishActivity(IBinder token) throws RemoteException {
        int callingPid = Binder.getCallingPid();
        ProcessRecord process = BProcessManagerService.get().findProcessByPid(callingPid);
        if (process == null) {
            return;
        }
        UserSpace userSpace = getOrCreateSpaceLocked(process.userId);
        synchronized (userSpace.mStack) {
            userSpace.mStack.onFinishActivity(process.userId, token);
        }
    }

    @Override
    public RunningAppProcessInfo getRunningAppProcesses(String callerPackage, int userId) throws RemoteException {
        ActivityManager manager = (ActivityManager)
                BlackBoxCore.getContext().getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> runningAppProcesses = manager.getRunningAppProcesses();
        Map<Integer, ActivityManager.RunningAppProcessInfo> runningProcessMap = new HashMap<>();
        for (ActivityManager.RunningAppProcessInfo runningProcess : runningAppProcesses) {
            runningProcessMap.put(runningProcess.pid, runningProcess);
        }
        List<ProcessRecord> packageProcessAsUser = BProcessManagerService.get().getPackageProcessAsUser(callerPackage, userId);

        RunningAppProcessInfo appProcessInfo = new RunningAppProcessInfo();
        for (ProcessRecord processRecord : packageProcessAsUser) {
            ActivityManager.RunningAppProcessInfo runningAppProcessInfo = runningProcessMap.get(processRecord.pid);
            if (runningAppProcessInfo != null) {
                runningAppProcessInfo.processName = processRecord.processName;
                appProcessInfo.mAppProcessInfoList.add(runningAppProcessInfo);
            }
        }
        return appProcessInfo;
    }

    @Override
    public RunningServiceInfo getRunningServices(String callerPackage, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        return userSpace.mActiveServices.getRunningServiceInfo(callerPackage, userId);
    }

    @Override
    public void scheduleBroadcastReceiver(Intent intent, PendingResultData pendingResultData, int userId) throws RemoteException {
        registrationReplyIf(intent, userId);
        List<ResolveInfo> resolves = BPackageManagerService.get().queryBroadcastReceivers(intent, GET_META_DATA, null, userId);


        if (resolves.isEmpty()) {
            NotificationChecks.probeCheckinDelivery(
                    intent.getAction(),
                    intent.getComponent() == null ? null
                            : intent.getComponent().getClassName(), 1);
            pendingResultData.build().finish();
            Slog.d(TAG, "scheduleBroadcastReceiver empty");
            return;
        }
        boolean scheduled = false;
        for (ResolveInfo resolve : resolves) {
            ProcessRecord processRecord = BProcessManagerService.get().findProcessRecord(resolve.activityInfo.packageName, resolve.activityInfo.processName, userId);
            boolean token = PushReceiver.tokenRequest(intent) &&
                    "com.google.android.gms".equals(resolve.activityInfo.packageName);
            boolean push = PushReceiver.targetsMuse(intent) &&
                    "com.facebook.aura".equals(resolve.activityInfo.packageName);
            if (processRecord == null || processRecord.bActivityThread == null) {
                NotificationChecks.probeCheckinDelivery(
                        intent.getAction(),
                        resolve.activityInfo.name, 2);
                if (token) NotificationChecks.record(Event.token_missing,userId);
                if (push) NotificationChecks.record(resolve.activityInfo.packageName.equals(resolve.activityInfo.processName)
                        ? Event.push_main_missing : Event.push_aux_missing,userId);
                continue;
            }
            if (!scheduled) {
                mBroadcastManager.sendBroadcast(pendingResultData);
                scheduled = true;
            }
            ReceiverData data = new ReceiverData();
            data.intent = intent;
            data.activityInfo = resolve.activityInfo;
            data.data = pendingResultData;
            try {
                processRecord.bActivityThread.scheduleReceiver(data);
                NotificationChecks.probeCheckinDelivery(
                        intent.getAction(),
                        resolve.activityInfo.name, 3);
                if (token) NotificationChecks.process(Event.token_queued,userId,processRecord.diagnosticNumber);
                if (push) NotificationChecks.process(Event.push_queued,userId,processRecord.diagnosticNumber);
            } catch (RemoteException failure) {
                NotificationChecks.probeCheckinDelivery(
                        intent.getAction(),
                        resolve.activityInfo.name, 4);
                if (push) NotificationChecks.process(Event.push_unavailable,userId,processRecord.diagnosticNumber);
                throw failure;
            }
        }
        // A resolved receiver can disappear before dispatch. There is no
        // asynchronous owner in that case, so do not wait for a timeout.
        if (!scheduled) pendingResultData.build().finish();
    }

    @Override
    public void finishBroadcast(PendingResultData data) throws RemoteException {
        mBroadcastManager.finishBroadcast(data);
    }

    @Override
    public String getCallingPackage(IBinder token, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mStack) {
            return userSpace.mStack.getCallingPackage(token, userId);
        }
    }

    @Override
    public ComponentName getCallingActivity(IBinder token, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mStack) {
            return userSpace.mStack.getCallingActivity(token, userId);
        }
    }

    @Override
    public void getIntentSender(IBinder target, String packageName, int uid, int userId) {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mIntentSenderRecords) {
            PendingIntentRecord record = new PendingIntentRecord();
            record.uid = uid;
            record.packageName = packageName;
            userSpace.mIntentSenderRecords.put(target, record);
        }
    }

    @Override
    public String getPackageForIntentSender(IBinder target, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mIntentSenderRecords) {
            PendingIntentRecord record = userSpace.mIntentSenderRecords.get(target);
            if (record != null) {
                return record.packageName;
            }
        }
        return null;
    }

    @Override
    public int getUidForIntentSender(IBinder target, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mIntentSenderRecords) {
            PendingIntentRecord record = userSpace.mIntentSenderRecords.get(target);
            if (record != null) {
                return record.uid;
            }
        }
        return -1;
    }

    @Override
    public void onStartCommand(Intent intent, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mActiveServices) {
            userSpace.mActiveServices.onStartCommand(intent, userId);
        }
    }

    @Override
    public UnbindRecord onServiceUnbind(Intent proxyIntent, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mActiveServices) {
            return userSpace.mActiveServices.onServiceUnbind(proxyIntent, userId);
        }
    }

    @Override
    public void onServiceDestroy(Intent proxyIntent, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mActiveServices) {
            userSpace.mActiveServices.onServiceDestroy(proxyIntent, userId);
        }
    }

    @Override
    public int stopService(Intent intent, String resolvedType, int userId) {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mActiveServices) {
            return userSpace.mActiveServices.stopService(intent, resolvedType, userId);
        }
    }

    @Override
    public Intent bindService(Intent service, IBinder binder, String resolvedType, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mActiveServices) {
            return userSpace.mActiveServices.bindService(service, binder, resolvedType, userId);
        }
    }

    @Override
    public void unbindService(IBinder binder, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mActiveServices) {
            userSpace.mActiveServices.unbindService(binder, userId);
        }
    }

    @Override
    public void stopServiceToken(ComponentName className, IBinder token, int userId) throws RemoteException {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mActiveServices) {
            userSpace.mActiveServices.stopServiceToken(className, token, userId);
        }
    }

    @Override
    public AppConfig initProcess(String packageName, String processName, int userId) throws RemoteException {
        ProcessRecord processRecord = BProcessManagerService.get().startProcessLocked(packageName, processName, userId, -1, Binder.getCallingPid());
        if (processRecord == null)
            return null;
        return processRecord.getClientConfig();
    }

    @Override
    public void restartProcess(String packageName, String processName, int userId) throws RemoteException {
        BProcessManagerService.get().restartAppProcess(packageName, processName, userId);
    }

    @Override
    public void startActivity(Intent intent, int userId) {
        UserSpace userSpace = getOrCreateSpaceLocked(userId);
        synchronized (userSpace.mStack) {
            userSpace.mStack.startActivityLocked(userId, intent, null, null, null, -1, -1, null);
        }
    }

    @Override
    public int startActivityAms(int userId, Intent intent, String resolvedType, IBinder resultTo, String resultWho, int requestCode, int flags, Bundle options) throws RemoteException {
        UserSpace space = getOrCreateSpaceLocked(userId);
        synchronized (space.mStack) {
            return space.mStack.startActivityLocked(userId, intent, resolvedType, resultTo, resultWho, requestCode, flags, options);
        }
    }

    @Override
    public int startActivities(int userId, Intent[] intent, String[] resolvedType, IBinder resultTo, Bundle options) throws RemoteException {
        UserSpace space = getOrCreateSpaceLocked(userId);
        synchronized (space.mStack) {
            return space.mStack.startActivitiesLocked(userId, intent, resolvedType, resultTo, options);
        }
    }

    private UserSpace getOrCreateSpaceLocked(int userId) {
        synchronized (mUserSpace) {
            UserSpace userSpace = mUserSpace.get(userId);
            if (userSpace != null)
                return userSpace;
            userSpace = new UserSpace();
            mUserSpace.put(userId, userSpace);
            return userSpace;
        }
    }

    @Override
    public void systemReady() {
        mBroadcastManager.startup();
    }
}
