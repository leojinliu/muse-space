package top.niunaijun.blackbox.core.system.notification;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;

import java.util.List;
import java.util.Locale;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.pm.IBPackageManagerService;
import top.niunaijun.blackbox.core.system.user.BUserInfo;

/**
 * 1.3.99: enumerate guest GMS/GSF components in diagnostics.
 *
 * .98 on device: trigger fail reason no_receiver=4 and the
 * explicit matrix sent 0/4, so guest PMS has no Trigger /
 * SecretCode receiver and no CheckinService under either
 * spelling in either package. Code review found no trimming:
 * BPackage copies every receiver/service from the parsed
 * manifest, and generatePackageInfo returns them all. But
 * guest GMS is installed FLAG_SYSTEM and parsed from the
 * host base APK only (applicationInfo.sourceDir), with no
 * split-APK handling anywhere, so components declared in
 * GMS splits / Chimera modules never enter guest PMS.
 *
 * This section judges that on device: per profile, guest
 * receivers/services totals plus every component whose name
 * contains checkin/gcm/c2dm/fcm/iid, against the same
 * numbers from the host PackageManager (read-only; host
 * merges splits). Guest totals far below host with host
 * hits missing in guest = split components never parsed.
 * Guest hits under other names = trigger target renamed.
 * No host hits either = this GMS build has no such
 * components at all.
 */
public final class GmsComponentInventory {
    private static final String[] PACKAGES = {
            "com.google.android.gms", "com.google.android.gsf"};
    private static final String[] KEYWORDS = {
            "checkin", "gcm", "c2dm", "fcm", "iid"};
    private static final int MAX_HITS_PER_PACKAGE = 60;
    private static final int FLAGS = PackageManager.GET_RECEIVERS
            | PackageManager.GET_SERVICES
            | PackageManager.MATCH_DISABLED_COMPONENTS;

    private GmsComponentInventory() { }

    public static String report(Context context) {
        StringBuilder out = new StringBuilder();
        out.append("\nGuest GMS/GSF component inventory (1.4.5; "
                + "hits = name contains checkin/gcm/c2dm/fcm/iid)");
        try {
            for (String pkg : PACKAGES) {
                appendHost(out, context, pkg);
            }
            BlackBoxCore core = BlackBoxCore.get();
            List<BUserInfo> users = core == null ? null : core.getUsers();
            // The same 60 component rows used to repeat for every profile.
            // Deduplicate only byte-identical guest summaries in this export.
            java.util.Map<String, Integer> seen = new java.util.HashMap<>();
            if (users != null) {
                for (BUserInfo user : users) {
                    if (user == null || user.id < 0) continue;
                    for (String pkg : PACKAGES) {
                        appendGuest(out, pkg, user.id, seen);
                    }
                }
            }
        } catch (RuntimeException | LinkageError e) {
            out.append("\ninventory error ").append(e.getClass().getSimpleName());
        }
        return out.toString();
    }

    private static void appendHost(StringBuilder out, Context context,
            String pkg) {
        try {
            PackageInfo pi = context.getPackageManager()
                    .getPackageInfo(pkg, FLAGS);
            int splits = pi.applicationInfo != null
                    && pi.applicationInfo.splitSourceDirs != null
                    ? pi.applicationInfo.splitSourceDirs.length : 0;
            out.append("\nhost ").append(pkg)
                    .append(" version=").append(pi.versionName)
                    .append(" splits=").append(splits);
            appendComponents(out, pi);
        } catch (PackageManager.NameNotFoundException e) {
            out.append("\nhost ").append(pkg).append(" not installed");
        } catch (RuntimeException | LinkageError e) {
            out.append("\nhost ").append(pkg).append(" error ")
                    .append(e.getClass().getSimpleName());
        }
    }

    private static void appendGuest(StringBuilder out, String pkg,
            int userId, java.util.Map<String, Integer> seen) {
        IBPackageManagerService pms = null;
        try {
            // 1.4.2: bounded daemon-side summary. The 1.4.0/1.4.1
            // full getPackageInfo(GET_RECEIVERS|GET_SERVICES)
            // for GMS failed every profile with
            // DeadObjectException while the small GSF query on
            // the same binder succeeded right after -- the
            // daemon was alive; the GMS reply parcel (hundreds
            // of components, each with ApplicationInfo) is too
            // large for the binder buffer. Totals + hits are
            // computed in the daemon and stay a few KB.
            pms = BlackBoxCore.getBPackageManager().getService();
            if (pms == null) {
                out.append("\nguest u").append(userId).append(' ')
                        .append(pkg).append(" pms_unavailable");
                return;
            }
            String summary = pms.getComponentInventory(pkg, userId);
            if (summary == null) {
                out.append("\nguest u").append(userId).append(' ')
                        .append(pkg).append(" not installed");
                return;
            }
            String key = pkg + "\n" + summary;
            Integer first = seen.get(key);
            if (first == null) seen.put(key, userId);
            out.append("\nguest u").append(userId).append(' ')
                    .append(pkg).append(' ').append(first == null ? summary : "same inventory as u" + first);
        } catch (android.os.DeadObjectException e) {
            // Distinguish reply-too-large from real daemon
            // death: if the binder still pings, the daemon
            // survived and the transaction itself failed.
            boolean alive = false;
            try {
                alive = pms != null && pms.asBinder().pingBinder()
                        && pms.asBinder().isBinderAlive();
            } catch (RuntimeException | LinkageError ignored) { }
            if (alive) {
                NotificationChecks.probeInventoryParcelTooLarge();
                out.append("\nguest u").append(userId).append(' ')
                        .append(pkg)
                        .append(" error parcel_too_large binder_alive");
            } else {
                NotificationChecks.probeDaemonDead();
                out.append("\nguest u").append(userId).append(' ')
                        .append(pkg)
                        .append(" error DeadObjectException daemon_dead");
            }
        } catch (RuntimeException | LinkageError
                | android.os.RemoteException e) {
            out.append("\nguest u").append(userId).append(' ')
                    .append(pkg)
                    .append(" error ").append(e.getClass().getSimpleName());
        }
    }

    private static void appendComponents(StringBuilder out, PackageInfo pi) {
        ActivityInfo[] receivers = pi.receivers;
        ServiceInfo[] services = pi.services;
        out.append(" receivers=").append(receivers == null ? 0 : receivers.length)
                .append(" services=").append(services == null ? 0 : services.length);
        int[] shown = {0};
        int[] hits = {0};
        if (receivers != null) {
            for (ActivityInfo info : receivers) {
                appendHit(out, "recv", info, shown, hits);
            }
        }
        if (services != null) {
            for (ServiceInfo info : services) {
                appendHit(out, "svc", info, shown, hits);
            }
        }
        out.append("\n  hits=").append(hits[0]);
        if (hits[0] > shown[0]) {
            out.append(" truncated, showing ").append(shown[0]);
        }
    }

    private static void appendHit(StringBuilder out, String kind,
            ComponentInfo info, int[] shown, int[] hits) {
        if (info == null || info.name == null) return;
        String lower = info.name.toLowerCase(Locale.US);
        for (String keyword : KEYWORDS) {
            if (!lower.contains(keyword)) continue;
            hits[0]++;
            if (shown[0] < MAX_HITS_PER_PACKAGE) {
                shown[0]++;
                out.append("\n  ").append(kind).append(' ').append(info.name)
                        .append(" enabled=").append(info.enabled)
                        .append(" exported=").append(info.exported)
                        .append(" process=").append(info.processName);
            }
            return;
        }
    }
}
