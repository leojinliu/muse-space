package top.niunaijun.blackbox.proxy;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.app.dispatcher.AppServiceDispatcher;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class ProxyService extends Service {
    public static final String TAG = "StubService";
    public static final String ACTION_KEEP_ALIVE = "com.local.musespace.KEEP_ALIVE";
    // 1.3.65: started-service hold for the GMS registration slot. The
    // BIND_IMPORTANT lease alone did not keep the slot process alive on
    // device (it died ~100-200ms after reg_lease_bound, right after the
    // registration unbind); a started service raises the process out of
    // the empty/cached state for the lease duration. Stop goes through
    // stopSelf(holdStartId) so a guest started service in the same slot
    // is never killed by our hold release (stopService would be).
    public static final String ACTION_REG_HOLD = "com.local.musespace.REG_HOLD";
    public static final String ACTION_REG_HOLD_STOP = "com.local.musespace.REG_HOLD_STOP";
    // 1.3.66: foreground-service hold. On device the started hold still
    // died by signal ~150ms after reg_lease_bound; a foreground service
    // is the strongest process hold Android offers. The notification
    // reuses the daemon's IMPORTANCE_MIN channel and wording, with a
    // per-slot id so simultaneous leases (up to four profiles) never
    // overwrite each other and one release cannot remove another
    // slot's foreground notification. Type dataSync: the manifest
    // already declares it for every ProxyService slot, the matching
    // permission is declared, and push registration is network data
    // work; specialUse would need a subtype property on all 50 slot
    // entries. targetSdk is 28, so the Android 12+ background-FGS start
    // restrictions and the dataSync runtime cap (target 35) do not
    // apply; the daemon is itself a foreground service either way.
    public static final String ACTION_REG_HOLD_FGS = "com.local.musespace.REG_HOLD_FGS";
    private static final String HOLD_CHANNEL_ID = "musespace_daemon_channel";
    private static final int HOLD_NOTIFY_BASE = 0x4d530000;
    private final Binder mKeepAliveBinder = new Binder();
    private int mHoldStartId = -1;
    private boolean mHoldForeground = false;

    private Notification holdNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null && manager.getNotificationChannel(HOLD_CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(HOLD_CHANNEL_ID,
                        "Muse Space Background", NotificationManager.IMPORTANCE_MIN);
                channel.setShowBadge(false);
                channel.setSound(null, null);
                channel.enableVibration(false);
                manager.createNotificationChannel(channel);
            }
        }
        int smallIcon = getApplicationInfo().icon;
        if (smallIcon == 0) smallIcon = android.R.drawable.ic_dialog_info;
        return new NotificationCompat.Builder(this, HOLD_CHANNEL_ID)
                .setContentTitle("Muse Space")
                .setContentText("Running in background")
                .setSmallIcon(smallIcon)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .setAutoCancel(false)
                .build();
    }

    // Must run before any validation: a startForegroundService dispatch
    // that does not reach startForeground promptly can get the slot
    // process stopped (ForegroundServiceDidNotStartInTimeException on
    // newer targets). Validate after, and drop foreground again if the
    // hold is not really ours.
    private boolean startHoldForeground(Intent intent) {
        int slot = intent.getIntExtra("keep_slot", -1);
        int id = HOLD_NOTIFY_BASE + (slot >= 0 && slot < 50 ? slot : 49);
        try {
            Notification notification = holdNotification();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    startForeground(id, notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                } catch (Throwable typeFailure) {
                    startForeground(id, notification);
                }
            } else {
                startForeground(id, notification);
            }
            return true;
        } catch (Throwable failure) {
            top.niunaijun.blackbox.core.system.notification.NotificationChecks.client(
                    top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client.gms_bind_hold_fgs_failed);
            return false;
        }
    }

    private void stopHoldForeground() {
        if (!mHoldForeground) return;
        mHoldForeground = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
                stopForeground(STOP_FOREGROUND_REMOVE);
            else
                stopForeground(true);
        } catch (Throwable ignored) { }
    }

    // Shared keep-alive identity check for bind and started hold. The
    // caller supplies keep_user/keep_slot; both must match this slot's
    // guest config, so a hold can only ever pin its own process.
    private boolean keepConfigValid(Intent intent, boolean hold) {
        if (!BActivityThread.currentActivityThread().isInit()) {
            // Enum only, guest ring (provider number via gms_bind_).
            top.niunaijun.blackbox.core.system.notification.NotificationChecks.client(
                    hold ? top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client.gms_bind_hold_reject_init
                            : top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client.gms_bind_keep_reject_init);
            return false;
        }
        top.niunaijun.blackbox.entity.AppConfig config = BActivityThread.getAppConfig();
        if (config == null || !("com.facebook.aura".equals(config.packageName)
                || "com.google.android.gms".equals(config.packageName))
                || config.processName == null
                || !(config.packageName.equals(config.processName) ||
                // GMS registration workers run in dotted processes
                // (com.google.android.gms.xxx) as well as colon ones;
                // both must be leasable or the worker dies unheld.
                ("com.google.android.gms".equals(config.packageName) &&
                        (config.processName.startsWith(config.packageName + ":") ||
                        config.processName.startsWith(config.packageName + "."))))
                || config.userId != intent.getIntExtra("keep_user", -1)
                || config.bpid != intent.getIntExtra("keep_slot", -1)) {
            top.niunaijun.blackbox.core.system.notification.NotificationChecks.client(
                    hold ? top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client.gms_bind_hold_reject_config
                            : top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client.gms_bind_keep_reject_config);
            return false;
        }
        return true;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        if (intent != null && ACTION_KEEP_ALIVE.equals(intent.getAction())) {
            return keepConfigValid(intent, false) ? mKeepAliveBinder : null;
        }
        return AppServiceDispatcher.get().onBind(intent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && (ACTION_REG_HOLD.equals(intent.getAction())
                || ACTION_REG_HOLD_FGS.equals(intent.getAction())
                || ACTION_REG_HOLD_STOP.equals(intent.getAction()))) {
            boolean fgs = ACTION_REG_HOLD_FGS.equals(intent.getAction());
            // Foreground first, validate second (see startHoldForeground).
            boolean foreground = fgs && startHoldForeground(intent);
            if (!keepConfigValid(intent, true)) {
                if (foreground) {
                    mHoldForeground = true;
                    stopHoldForeground();
                }
                // Only self-stop when no real hold is recorded, so a
                // stale dispatch into a reused slot cannot destroy a
                // guest started service that superseded it.
                if (mHoldStartId < 0) stopSelf(startId);
                return START_NOT_STICKY;
            }
            if (ACTION_REG_HOLD_STOP.equals(intent.getAction())) {
                if (mHoldStartId > 0) {
                    int holdId = mHoldStartId;
                    mHoldStartId = -1;
                    stopHoldForeground();
                    // Only stops if no newer start (e.g. a guest service)
                    // superseded the hold; that newer start holds the
                    // process anyway, so either way nothing leaks.
                    stopSelf(holdId);
                }
            } else {
                mHoldStartId = startId;
                if (foreground) {
                    mHoldForeground = true;
                    top.niunaijun.blackbox.core.system.notification.NotificationChecks.client(
                            top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client.gms_bind_hold_fgs_ok);
                }
                // If startForeground failed in the slot, this start is
                // still a started-service hold (the 1.3.65 fallback);
                // gms_bind_hold_fgs_failed in the guest ring says so.
            }
            return START_NOT_STICKY;
        }
        if (intent != null && intent.hasExtra("_B_|_P_target_")) {
            intent.setExtrasClassLoader(getClassLoader());
            ProxyPendingRecord pending = ProxyPendingRecord.create(intent);
            // 1.3.93: service-type PendingIntent fired into the
            // guest; category only, target never recorded. The
            // .92 broadcast-only fired probe could not see this.
            try {
                top.niunaijun.blackbox.core.system.notification.NotificationChecks
                        .probeAlarmServiceFired(
                                pending.mTarget == null ? null
                                        : pending.mTarget.getAction(),
                                pending.mTarget == null
                                        || pending.mTarget.getComponent() == null
                                        ? null
                                        : pending.mTarget.getComponent()
                                                .getClassName());
            } catch (Throwable ignored) { }
            if (pending.mTarget != null) {
                BlackBoxCore.getBActivityManager().startService(pending.mTarget, null, false, pending.mUserId);
            }
            return START_NOT_STICKY;
        }
        AppServiceDispatcher.get().onStartCommand(intent, flags, startId);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        mHoldStartId = -1;
        mHoldForeground = false;
        super.onDestroy();
        AppServiceDispatcher.get().onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        AppServiceDispatcher.get().onConfigurationChanged(newConfig);
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        AppServiceDispatcher.get().onLowMemory();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        AppServiceDispatcher.get().onTrimMemory(level);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (intent != null && ACTION_KEEP_ALIVE.equals(intent.getAction())) {
            return false;
        }
        AppServiceDispatcher.get().onUnbind(intent);
        return false;
    }

    private void showNotification() {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(getApplicationContext(), getPackageName() + ".blackbox_proxy")
                .setPriority(NotificationCompat.PRIORITY_MAX);
        if (BuildCompat.isOreo()) {
            startForeground(BlackBoxCore.getHostPkg().hashCode(), builder.build());
        }
    }

    public static class P0 extends ProxyService {

    }

    public static class P1 extends ProxyService {

    }

    public static class P2 extends ProxyService {

    }

    public static class P3 extends ProxyService {

    }

    public static class P4 extends ProxyService {

    }

    public static class P5 extends ProxyService {

    }

    public static class P6 extends ProxyService {

    }

    public static class P7 extends ProxyService {

    }

    public static class P8 extends ProxyService {

    }

    public static class P9 extends ProxyService {

    }

    public static class P10 extends ProxyService {

    }

    public static class P11 extends ProxyService {

    }

    public static class P12 extends ProxyService {

    }

    public static class P13 extends ProxyService {

    }

    public static class P14 extends ProxyService {

    }

    public static class P15 extends ProxyService {

    }

    public static class P16 extends ProxyService {

    }

    public static class P17 extends ProxyService {

    }

    public static class P18 extends ProxyService {

    }

    public static class P19 extends ProxyService {

    }

    public static class P20 extends ProxyService {

    }

    public static class P21 extends ProxyService {

    }

    public static class P22 extends ProxyService {

    }

    public static class P23 extends ProxyService {

    }

    public static class P24 extends ProxyService {

    }

    public static class P25 extends ProxyService {

    }

    public static class P26 extends ProxyService {

    }

    public static class P27 extends ProxyService {

    }

    public static class P28 extends ProxyService {

    }

    public static class P29 extends ProxyService {

    }

    public static class P30 extends ProxyService {

    }

    public static class P31 extends ProxyService {

    }

    public static class P32 extends ProxyService {

    }

    public static class P33 extends ProxyService {

    }

    public static class P34 extends ProxyService {

    }

    public static class P35 extends ProxyService {

    }

    public static class P36 extends ProxyService {

    }

    public static class P37 extends ProxyService {

    }

    public static class P38 extends ProxyService {

    }

    public static class P39 extends ProxyService {

    }

    public static class P40 extends ProxyService {

    }

    public static class P41 extends ProxyService {

    }

    public static class P42 extends ProxyService {

    }

    public static class P43 extends ProxyService {

    }

    public static class P44 extends ProxyService {

    }

    public static class P45 extends ProxyService {

    }

    public static class P46 extends ProxyService {

    }

    public static class P47 extends ProxyService {

    }

    public static class P48 extends ProxyService {

    }

    public static class P49 extends ProxyService {

    }
}
