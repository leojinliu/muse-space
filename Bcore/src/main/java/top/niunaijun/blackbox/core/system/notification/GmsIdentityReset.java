package top.niunaijun.blackbox.core.system.notification;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.user.BUserInfo;

/**
 * 1.3.91 one-time migration: clear guest GMS/GSF data per
 * profile so guest GMS re-checkins with a self-consistent
 * identity. .90 routed the GSF authority to the guest
 * provider, but the old checkin identity stayed cached in
 * guest GMS data and c2dm kept returning -19
 * ERR_AUTHENTICATION_FAILED.
 *
 * Scope: only com.google.android.gms and
 * com.google.android.gsf inside each guest profile, via
 * clearPackage (kills that package's guest processes first,
 * then deletes its guest data dirs). Muse guest login data
 * and host system GMS/GSF are never touched.
 *
 * Anti-repeat: one marker file per profile in the host
 * no-backup files dir, written only after both packages
 * clear; a failure leaves no marker and retries next launch.
 */
public final class GmsIdentityReset {
    private static final String MARKER_PREFIX = "gms-identity-reset-v91-";
    private static final String[] PACKAGES = {
            "com.google.android.gms",
            "com.google.android.gsf"
    };
    private static volatile boolean started;

    private GmsIdentityReset() { }

    /** Main process only; runs on a background thread. */
    public static void runOnceAsync() {
        if (started) return;
        started = true;
        Thread thread = new Thread(GmsIdentityReset::runOnce, "gms-identity-reset");
        thread.setDaemon(true);
        thread.start();
    }

    private static void runOnce() {
        try {
            BlackBoxCore core = BlackBoxCore.get();
            Context context = BlackBoxCore.getContext();
            if (core == null || context == null) return;
            List<BUserInfo> users = core.getUsers();
            if (users == null) return;
            for (BUserInfo user : users) {
                if (user == null || user.id < 0) continue;
                File marker = new File(context.getNoBackupFilesDir(),
                        MARKER_PREFIX + user.id);
                if (marker.exists()) {
                    NotificationChecks.probeGmsReset(2, user.id);
                    continue;
                }
                boolean ok = true;
                boolean anyInstalled = false;
                for (String pkg : PACKAGES) {
                    try {
                        if (!core.isInstalled(pkg, user.id)) continue;
                        anyInstalled = true;
                        // clearPackage kills the package's guest
                        // processes before deleting its data, so
                        // a running guest GMS cannot write the old
                        // identity back.
                        core.clearPackage(pkg, user.id);
                    } catch (RuntimeException | LinkageError e) {
                        ok = false;
                    }
                }
                if (ok && writeMarker(marker)) {
                    NotificationChecks.probeGmsReset(anyInstalled ? 0 : 2, user.id);
                } else {
                    NotificationChecks.probeGmsReset(1, user.id);
                }
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }

    private static boolean writeMarker(File marker) {
        try (FileOutputStream out = new FileOutputStream(marker)) {
            out.write(1);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
