package top.niunaijun.blackbox.core.system.notification;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.pm.IBPackageManagerService;
import top.niunaijun.blackbox.entity.am.RunningAppProcessInfo;
import top.niunaijun.blackbox.core.system.user.BUserInfo;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;

/**
 * 1.3.96: actively trigger guest GMS checkin per profile.
 *
 * .95 cumulative counters proved guest GMS never schedules
 * checkin itself: in ~1h it created 126 MCS broadcast
 * PendingIntents and zero checkin PendingIntents/jobs, so
 * c2dm keeps returning -19 AUTHENTICATION_FAILED (no valid
 * android_id/security token pair). Alarm delivery works;
 * there is simply no checkin alarm to deliver.
 *
 * Trigger: broadcast android.server.checkin.CHECKIN. This is
 * the action microG's checkin TriggerReceiver registers for,
 * the action microG's GCM TriggerReceiver sends explicitly
 * when androidId == 0, and the documented force-checkin
 * broadcast for real GApps (am broadcast -a
 * android.server.checkin.CHECKIN). Delivery reuses the
 * existing guest broadcast path: BActivityManager
 * .sendBroadcast resolves guest receivers and returns the
 * host shadow intent, ProxyBroadcastRecord.saveStub embeds
 * the guest target, and the host broadcast reaches the
 * dynamically registered ProxyBroadcastReceiver, which
 * schedules it into the guest. scheduleBroadcastReceiver
 * only delivers to a running guest process, so we wait for
 * the receiver's process (bounded retries) before sending.
 *
 * Throttle: one attempt per profile per 6h, marker with the
 * last-sent timestamp in host no-backup storage, written
 * only after a send. No receiver / process never came up
 * leaves no marker and retries next launch. Guest login
 * data and host GMS/GSF are never touched.
 */
public final class GmsCheckinTrigger {
    // 1.4.0: package/process records live in the service
    // process (SystemCallProvider -> BlackBoxSystem.startup
    // -> BPackageManagerService.systemReady scanPackage).
    // This trigger runs in the main process, where
    // BPackageManagerService.get() / BProcessManagerService
    // .get() are separate, never-initialized singletons with
    // empty maps -- that is why .96-.99 found no receiver
    // (no_receiver=8) while core.isInstalled, which goes
    // through the binder client, said GMS was installed.
    // Query the daemon over binder instead: the raw service
    // (not BPackageManager.getPackageInfo, whose fallback
    // fabricates a fake PackageInfo) and the activity
    // manager's running-process list.
    private static IBPackageManagerService pms() {
        try {
            return BlackBoxCore.getBPackageManager().getService();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static boolean processUp(String pkg,
            String processName, int userId) {
        String want = processName == null ? pkg : processName;
        try {
            RunningAppProcessInfo info = BlackBoxCore
                    .getBActivityManager()
                    .getRunningAppProcesses(pkg, userId);
            if (info == null || info.mAppProcessInfoList == null)
                return false;
            for (android.app.ActivityManager
                    .RunningAppProcessInfo proc
                    : info.mAppProcessInfoList) {
                if (proc != null && want.equals(proc.processName))
                    return true;
            }
        } catch (RuntimeException | LinkageError
                | android.os.RemoteException e) {
            return false;
        }
        return false;
    }

    static final String ACTION = "android.server.checkin.CHECKIN";
    // 1.4.2 throttle: sent alone no longer earns 6h. The old
    // v96 marker (written on sent, which only proves the
    // broadcast entered the host send path) is ignored, so
    // profiles that never actually checked in re-trigger.
    // New marker kinds: 'a' activity observed after sent
    // (svc checkin bind/start delta, phenotype excluded;
    // global counter, so attribution is weak) = 6h,
    // 'c' sent cooldown = 30m, 'f' fail backoff = 10m.
    // 1.4.4: new marker prefix, so 1.4.3's 6h activity
    // markers (written on implicit sent + svc start, which
    // proved not to complete checkin) do not block the
    // first SecretCode attempt for hours after upgrade.
    // 1.4.6: prefix again, so 1.4.5 markers (written on
    // implicit sent while SecretCode failed 0/4) do not
    // block the fixed SecretCode retry.
    // 1.4.7: prefix again for the delivery-probe retry
    // (1.4.6 secret sent 4/4, completion still zero).
    // 1.4.9: prefix again so the presence-candidate
    // recording build also re-runs the checkin trigger
    // instead of sitting out a 1.4.8 cooldown.
    // 1.5.0: prefix again so the budgeted-candidate /
    // fitted-export build re-runs it after upgrade.
    private static final String MARKER_PREFIX = "checkin-trigger-v1913-";
    private static final long ACTIVITY_MS = 6L * 60 * 60 * 1000;
    private static final long COOLDOWN_MS = 30L * 60 * 1000;
    private static final long FAIL_BACKOFF_MS = 10L * 60 * 1000;
    private static final long INITIAL_DELAY_MS = 15000;
    // 1.4.2: was 20x30s per profile, sequential -- one
    // profile waiting on its GMS process blocked the rest
    // for 10 minutes. 6x10s is enough for a starting guest.
    private static final int MAX_WAIT_TRIES = 6;
    private static final long WAIT_STEP_MS = 10000;
    private static volatile boolean started;

    private GmsCheckinTrigger() { }

    /** Main process only; runs on a background thread. */
    public static void runOnceAsync() {
        if (started) return;
        started = true;
        Thread thread = new Thread(GmsCheckinTrigger::runOnce,
                "gms-checkin-trigger");
        thread.setDaemon(true);
        thread.start();
    }

    private static void runOnce() {
        NotificationChecks.probeCheckinTriggerThread(true);
        startHeartbeat();
        try {
            Thread.sleep(INITIAL_DELAY_MS);
            BlackBoxCore core = BlackBoxCore.get();
            Context context = BlackBoxCore.getContext();
            if (core == null || context == null) return;
            List<BUserInfo> users = core.getUsers();
            if (users == null) return;
            for (BUserInfo user : users) {
                if (user == null || user.id < 0) continue;
                try {
                    triggerForUser(core, context, user.id);
                } catch (RuntimeException | LinkageError e) {
                    NotificationChecks.probeCheckinTriggerFail(3);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | LinkageError ignored) {
        } finally {
            NotificationChecks.probeCheckinTriggerThread(false);
        }
    }

    // 1.3.98 freeze probe: sample host main-thread
    // responsiveness for the first minutes after launch.
    // A sample that runs >5s late marks the main thread as
    // blocked during that window; it does not by itself
    // identify the blocker. 10 samples, 60s apart.
    private static void startHeartbeat() {
        try {
            android.os.Handler handler = new android.os.Handler(
                    android.os.Looper.getMainLooper());
            final long[] due = {System.currentTimeMillis() + 20000};
            final int[] samples = {0};
            Runnable tick = new Runnable() {
                @Override public void run() {
                    long late = System.currentTimeMillis() - due[0];
                    NotificationChecks.probeMainHeartbeat(late > 5000);
                    if (++samples[0] >= 10) return;
                    due[0] = System.currentTimeMillis() + 60000;
                    handler.postDelayed(this, 60000);
                }
            };
            handler.postDelayed(tick, 20000);
        } catch (RuntimeException | LinkageError ignored) { }
    }

    private static void triggerForUser(BlackBoxCore core,
            Context context, int userId) {
        if (!core.isInstalled("com.google.android.gms", userId)
                && !core.isInstalled("com.google.android.gsf", userId)) {
            NotificationChecks.probeTriggerSkipReason(true);
            NotificationChecks.probeCheckinTriggerResult(2);
            return;
        }
        File marker = new File(context.getNoBackupFilesDir(),
                MARKER_PREFIX + userId);
        if (markerActive(marker)) {
            NotificationChecks.probeTriggerSkipReason(false);
            NotificationChecks.probeCheckinTriggerResult(2);
            return;
        }
        int activityBefore =
                NotificationChecks.svcCheckinActivityCount();
        // 1.4.4: SecretCode first, implicit second. 1.4.3
        // device log: implicit sent 4/4 and CheckinService
        // started, but no gservices read/write and no DNS
        // were observed -- the service exits before identity
        // /network, consistent with a checkin_enabled gate.
        // In clone implementations the SecretCode receiver
        // writes checkin_enabled back to true and forces a
        // checkin; the .98 explicit matrix never ran because
        // implicit counted as sent. Send SecretCode
        // explicitly first (gate), wait briefly, then the
        // implicit force CHECKIN (trigger). Counted apart.
        boolean secretSent = trySecretCode(context, userId);
        NotificationChecks.probeSecretCodeTrigger(secretSent);
        if (secretSent) {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        int failReason = tryImplicit(context, userId);
        if (failReason < 0 || secretSent) {
            afterSent(marker, activityBefore);
            NotificationChecks.probeCheckinTriggerResult(0);
            return;
        }
        // 1.3.98: implicit delivery failed on device 4/4.
        // android.server.checkin.CHECKIN is not on the
        // Android 8+ implicit-broadcast exemption list, and
        // the receiver may be exported=false or permission
        // gated, so queryBroadcastReceivers can legitimately
        // find nothing. Fall back to explicit components:
        // modern GMS manifest analysis confirms
        // checkin.CheckinService and a SecretCodeReceiver;
        // microG/GSF clones register TriggerReceiver for
        // this action and read force=true. Class spelling
        // ($TriggerReceiver vs TriggerReceiver) and package
        // (gms vs gsf) vary by build, so try the matrix and
        // let getReceiverInfo decide existence. Delivery
        // still goes through the guest broadcast path, i.e.
        // with guest identity, not as a host app.
        if (tryExplicit(context, userId)) {
            afterSent(marker, activityBefore);
            NotificationChecks.probeCheckinTriggerExplicit(true);
            NotificationChecks.probeCheckinTriggerResult(0);
            return;
        }
        writeMarker(marker, 'f', System.currentTimeMillis());
        NotificationChecks.probeCheckinTriggerExplicit(false);
        NotificationChecks.probeCheckinTriggerFail(failReason);
    }

    // Returns -1 when sent, else the failure reason code
    // understood by probeCheckinTriggerFail.
    private static int tryImplicit(Context context, int userId) {
        Intent target = new Intent(ACTION);
        target.putExtra("force", true);
        boolean receiverSeen = false;
        boolean processUp = false;
        for (int attempt = 0; attempt < MAX_WAIT_TRIES && !processUp;
                attempt++) {
            List<ResolveInfo> resolves;
            try {
                IBPackageManagerService pms = pms();
                if (pms == null) return 4;
                resolves = pms.queryBroadcastReceivers(target,
                                android.content.pm.PackageManager
                                        .MATCH_DISABLED_COMPONENTS
                                        | android.content.pm.PackageManager
                                        .MATCH_ALL,
                                null, userId);
            } catch (android.os.DeadObjectException e) {
                NotificationChecks.probeDaemonDead();
                return 4;
            } catch (android.os.RemoteException e) {
                return 4;
            }
            if (resolves != null) {
                for (ResolveInfo resolve : resolves) {
                    if (resolve == null || resolve.activityInfo == null)
                        continue;
                    String pkg = resolve.activityInfo.packageName;
                    if (!"com.google.android.gms".equals(pkg)
                            && !"com.google.android.gsf".equals(pkg))
                        continue;
                    receiverSeen = true;
                    if (processUp(pkg,
                            resolve.activityInfo.processName,
                            userId)) {
                        processUp = true;
                        break;
                    }
                }
            }
            if (!receiverSeen) break;
            if (processUp) NotificationChecks.probeTriggerWait(1);
            if (!processUp) {
                NotificationChecks.probeTriggerWait(0);
                try {
                    Thread.sleep(WAIT_STEP_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return 3;
                }
            }
        }
        if (!receiverSeen) return 0;
        if (!processUp) {
            NotificationChecks.probeTriggerWait(2);
            return 1;
        }
        return sendGuestBroadcast(context, target, userId) == 0 ? -1 : 2;
    }

    // Returns 0 sent, 2 shadow_null, 3 security_exception,
    // 4 other exception (probeSecretCodeFailReason codes;
    // boolean callers compare == 0).
    private static int sendGuestBroadcast(Context context,
            Intent target, int userId) {
        try {
            Intent shadow = BlackBoxCore.getBActivityManager()
                    .sendBroadcast(target, null, userId);
            if (shadow == null) return 2;
            // 1.4.4 (Codex review): the daemon shadow carries
            // only the target action, no data/component, and
            // reaches ProxyBroadcastReceiver only if a
            // dynamically registered guest intent-filter
            // matches it. The SecretCode filter requires
            // android_secret_code data, which the shadow
            // lacks, so it would never arrive. Point the
            // shadow explicitly at the proxy receiver (same
            // as the PendingIntent broadcast path); the stub
            // extra still carries the real guest target.
            shadow.setComponent(new android.content.ComponentName(
                    BlackBoxCore.getHostPkg(),
                    "top.niunaijun.blackbox.proxy"
                            + ".ProxyBroadcastReceiver"));
            // 1.4.6 root cause: the daemon shadow carries
            // the target action. For SecretCode that action
            // is android.provider.Telephony.SECRET_CODE, a
            // protected broadcast only the system may send,
            // so the host sendBroadcast below threw
            // SecurityException, swallowed here as a plain
            // false -- 1.4.5 device log secret sent/fail
            // 0/4 while implicit CHECKIN (not protected)
            // sent 4/4. The shadow is only a carrier to
            // ProxyBroadcastReceiver (explicit component);
            // the stub extra carries the real guest target
            // with its action/data/component intact. Give
            // the carrier the manifest stub_receiver action.
            shadow.setAction(BlackBoxCore.getHostPkg()
                    + ".stub_receiver");
            shadow.setData(null);
            ProxyBroadcastRecord.saveStub(shadow, target, userId);
            context.sendBroadcast(shadow);
            return 0;
        } catch (SecurityException e) {
            return 3;
        } catch (RuntimeException | LinkageError e) {
            return 4;
        }
    }

    // 1.4.4: explicit SecretCode broadcast to the guest
    // checkin SecretCodeReceiver (host manifest confirms
    // com.google.android.gms.checkin
    // .CheckinServiceSecretCodeReceiver, exported=true;
    // guest existence verified via getReceiverInfo, process
    // waited for, delivery through the guest broadcast
    // path with guest identity). Explicit component
    // resolves in guest PMS regardless of intent-filter,
    // and component != null means ProxyBroadcastReceiver
    // does not dynamic-rebroadcast it (no loop path).
    private static boolean trySecretCode(Context context,
            int userId) {
        int failReason = 0; // no_receiver until seen otherwise
        String[] pkgs = {"com.google.android.gms",
                "com.google.android.gsf"};
        String[] receivers = {
                ".checkin.CheckinServiceSecretCodeReceiver",
                ".checkin.CheckinService$SecretCodeReceiver"};
        for (String pkg : pkgs) {
            for (String cls : receivers) {
                android.content.ComponentName comp =
                        new android.content.ComponentName(pkg,
                                pkg + cls);
                android.content.pm.ActivityInfo info;
                try {
                    IBPackageManagerService pms = pms();
                    if (pms == null) continue;
                    info = pms.getReceiverInfo(comp,
                            android.content.pm.PackageManager
                                    .MATCH_DISABLED_COMPONENTS,
                            userId);
                } catch (RuntimeException | LinkageError
                        | android.os.RemoteException e) {
                    continue;
                }
                if (info == null) continue;
                if (!waitProcess(pkg, info.processName, userId)) {
                    failReason = 1;
                    continue;
                }
                Intent target = new Intent(
                        "android.provider.Telephony.SECRET_CODE");
                target.setComponent(comp);
                target.setData(android.net.Uri.parse(
                        "android_secret_code://2432546"));
                target.putExtra("force", true);
                int sent = sendGuestBroadcast(context, target,
                        userId);
                if (sent == 0) return true;
                failReason = sent;
            }
        }
        NotificationChecks.probeSecretCodeFailReason(failReason);
        return false;
    }

    private static boolean tryExplicit(Context context, int userId) {
        String[] pkgs = {"com.google.android.gms",
                "com.google.android.gsf"};
        String[] receivers = {
                ".checkin.CheckinService$TriggerReceiver",
                ".checkin.CheckinServiceTriggerReceiver",
                ".checkin.CheckinService$SecretCodeReceiver",
                ".checkin.CheckinServiceSecretCodeReceiver"};
        for (String pkg : pkgs) {
            for (String cls : receivers) {
                android.content.ComponentName comp =
                        new android.content.ComponentName(pkg, pkg + cls);
                android.content.pm.ActivityInfo info;
                try {
                    IBPackageManagerService pms = pms();
                    if (pms == null) continue;
                    info = pms.getReceiverInfo(
                            comp, android.content.pm.PackageManager
                                    .MATCH_DISABLED_COMPONENTS, userId);
                } catch (RuntimeException | LinkageError
                        | android.os.RemoteException e) {
                    continue;
                }
                if (info == null) continue;
                if (!waitProcess(pkg, info.processName, userId))
                    continue;
                boolean secret = cls.contains("SecretCode");
                Intent target = new Intent(secret
                        ? "android.provider.Telephony.SECRET_CODE"
                        : ACTION);
                target.setComponent(comp);
                if (secret) {
                    target.setData(android.net.Uri.parse(
                            "android_secret_code://2432546"));
                }
                target.putExtra("force", true);
                if (sendGuestBroadcast(context, target, userId) == 0)
                    return true;
            }
        }
        // Last resort: explicit CheckinService start. Modern
        // GMS may route this through a Chimera proxy and drop
        // it, but existence is verified via getServiceInfo
        // first, so this never fires into the void blindly.
        for (String pkg : pkgs) {
            android.content.ComponentName comp =
                    new android.content.ComponentName(pkg,
                            pkg + ".checkin.CheckinService");
            android.content.pm.ServiceInfo info;
            try {
                IBPackageManagerService pms = pms();
                if (pms == null) continue;
                info = pms.getServiceInfo(
                        comp, android.content.pm.PackageManager
                                .MATCH_DISABLED_COMPONENTS, userId);
            } catch (RuntimeException | LinkageError
                        | android.os.RemoteException e) {
                continue;
            }
            if (info == null) continue;
            Intent target = new Intent(ACTION);
            target.setComponent(comp);
            target.putExtra("force", true);
            try {
                // Null means the daemon did not start it;
                // counting that as sent would write the 6h
                // throttle marker on a false success.
                if (BlackBoxCore.getBActivityManager()
                        .startService(target, null, false, userId)
                        != null) return true;
            } catch (RuntimeException | LinkageError e) {
                // try next package
            }
        }
        return false;
    }

    private static boolean waitProcess(String pkg, String processName,
            int userId) {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (processUp(pkg, processName, userId)) return true;
            try {
                Thread.sleep(10000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return processUp(pkg, processName, userId);
    }

    // After a sent: watch up to 60s for svc checkin activity
    // (bind/start delta, phenotype excluded). Observed
    // activity earns the 6h marker; otherwise only the 30m
    // sent cooldown. The counter is global, so this proves
    // checkin activity somewhere, not this profile's
    // completion -- hence 'activity', not 'success'.
    private static void afterSent(File marker, int activityBefore) {
        if (activityBefore >= 0) {
            for (int i = 0; i < 6; i++) {
                try {
                    Thread.sleep(10000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                int now = NotificationChecks.svcCheckinActivityCount();
                if (now > activityBefore) {
                    writeMarker(marker, 'a',
                            System.currentTimeMillis());
                    NotificationChecks.probeTriggerActivityMarker();
                    return;
                }
            }
        }
        writeMarker(marker, 'c', System.currentTimeMillis());
    }

    private static boolean markerActive(File marker) {
        try {
            String text = new String(Files.readAllBytes(marker.toPath()),
                    StandardCharsets.UTF_8).trim();
            if (text.length() < 3) return false;
            char kind = text.charAt(0);
            long when = Long.parseLong(text.substring(2));
            long span = kind == 'a' ? ACTIVITY_MS
                    : kind == 'c' ? COOLDOWN_MS
                    : kind == 'f' ? FAIL_BACKOFF_MS : 0;
            return span > 0
                    && System.currentTimeMillis() - when < span;
        } catch (Exception e) {
            return false;
        }
    }

    private static void writeMarker(File marker, char kind, long when) {
        try (FileOutputStream out = new FileOutputStream(marker)) {
            out.write((kind + " " + when)
                    .getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }
}
