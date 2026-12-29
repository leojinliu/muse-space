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
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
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
    static final String ACTION = "android.server.checkin.CHECKIN";
    private static final String MARKER_PREFIX = "checkin-trigger-v96-";
    private static final long THROTTLE_MS = 6L * 60 * 60 * 1000;
    private static final long INITIAL_DELAY_MS = 15000;
    private static final int MAX_WAIT_TRIES = 20;
    private static final long WAIT_STEP_MS = 30000;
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
                    NotificationChecks.probeCheckinTriggerResult(1);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | LinkageError ignored) { }
    }

    private static void triggerForUser(BlackBoxCore core,
            Context context, int userId) {
        if (!core.isInstalled("com.google.android.gms", userId)
                && !core.isInstalled("com.google.android.gsf", userId)) {
            NotificationChecks.probeCheckinTriggerResult(2);
            return;
        }
        File marker = new File(context.getNoBackupFilesDir(),
                MARKER_PREFIX + userId);
        long last = readMarker(marker);
        if (last > 0 && System.currentTimeMillis() - last < THROTTLE_MS) {
            NotificationChecks.probeCheckinTriggerResult(2);
            return;
        }
        Intent target = new Intent(ACTION);
        // No package restriction: the checkin receiver may
        // live in GMS or GSF depending on the GApps build;
        // delivery below filters resolves to those two.
        target.putExtra("force", true);
        // scheduleBroadcastReceiver drops delivery when the
        // receiver process is not running, so resolve first
        // and wait (bounded) for that process to exist.
        boolean receiverSeen = false;
        boolean processUp = false;
        for (int attempt = 0; attempt < MAX_WAIT_TRIES && !processUp;
                attempt++) {
            List<ResolveInfo> resolves;
            try {
                resolves = BPackageManagerService.get()
                        .queryBroadcastReceivers(target, 0, null, userId);
            } catch (android.os.RemoteException e) {
                NotificationChecks.probeCheckinTriggerResult(1);
                return;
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
                    if (BProcessManagerService.get().findProcessRecord(
                            pkg, resolve.activityInfo.processName,
                            userId) != null) {
                        processUp = true;
                        break;
                    }
                }
            }
            if (!receiverSeen) break;
            if (!processUp) {
                try {
                    Thread.sleep(WAIT_STEP_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        if (!receiverSeen || !processUp) {
            NotificationChecks.probeCheckinTriggerResult(1);
            return;
        }
        Intent shadow = BlackBoxCore.getBActivityManager()
                .sendBroadcast(target, null, userId);
        if (shadow == null) {
            NotificationChecks.probeCheckinTriggerResult(1);
            return;
        }
        ProxyBroadcastRecord.saveStub(shadow, target, userId);
        context.sendBroadcast(shadow);
        writeMarker(marker, System.currentTimeMillis());
        NotificationChecks.probeCheckinTriggerResult(0);
    }

    private static long readMarker(File marker) {
        try {
            String text = new String(Files.readAllBytes(marker.toPath()),
                    StandardCharsets.UTF_8).trim();
            return Long.parseLong(text);
        } catch (Exception e) {
            return 0;
        }
    }

    private static void writeMarker(File marker, long when) {
        try (FileOutputStream out = new FileOutputStream(marker)) {
            out.write(Long.toString(when)
                    .getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }
}
