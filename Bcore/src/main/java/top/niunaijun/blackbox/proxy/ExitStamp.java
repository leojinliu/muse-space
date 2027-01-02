package top.niunaijun.blackbox.proxy;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import java.nio.charset.StandardCharsets;
import top.niunaijun.blackbox.DualWatch;
import top.niunaijun.blackbox.entity.AppConfig;

/** Stamp Android's own exit record from inside the process being described.
 * A reused :pN does not inherit the former process's Android state summary.
 * No identifier from this channel is a permission or a navigation input. */
final class ExitStamp {
    private static final Object WRITE_LOCK = new Object();
    private static volatile String attached;

    static String role(String pkg, String name) {
        if ("com.facebook.aura".equals(pkg))
            return pkg.equals(name) ? "muse_main" : "muse_child";
        if ("com.google.android.gms".equals(pkg)) {
            if (pkg.equals(name)) return "gms_main";
            if ("com.google.android.gms:persistent".equals(name)) return "gms_persistent";
            if ("com.google.android.gms:unstable".equals(name)) return "gms_unstable";
            return "gms_child";
        }
        if ("com.android.vending".equals(pkg)) return "play_store";
        if ("com.google.android.gsf".equals(pkg)) return "gsf";
        return "other_guest";
    }

    static synchronized void attach(Context ctx, AppConfig app, Bundle args) {
        if (Build.VERSION.SDK_INT < 30 || ctx == null) return;
        String epoch = args.getString("_ms_exit_epoch");
        String alias = args.getString("_ms_trace_label");
        int number = args.getInt("_ms_process_number",0);
        if (epoch == null || !epoch.matches("[0-9a-f]{16}") ||
                alias == null || !alias.matches("[0-9a-f]{6}") ||
                number <= 0 || number > 999999 || app.bpid < 0 || app.bpid >= 50) return;
        String link = "J" + epoch + "P" + number;
        String role = role(app.packageName, app.processName);
        String tag = "MS15/" + app.bpid + "/" + role + "/" + alias + "/" + link;
        if (tag.equals(attached)) return;
        // A second, different init in the same VM makes the previous ownership
        // ambiguous. Invalidate rather than transfer its Space link.
        boolean conflict = attached != null;
        attached = conflict ? "" : tag;
        DualWatch.exitLink = !conflict && "muse_main".equals(role) ? link : null;
        String snapshot = attached;
        long at = System.currentTimeMillis();
        Thread writer = new Thread(() -> write(ctx, snapshot, at), "MuseExitStamp");
        writer.setDaemon(true);
        writer.start();
    }

    @android.annotation.TargetApi(30)
    private static void write(Context ctx, String snapshot, long at) {
        try {
            ActivityManager am = ctx.getSystemService(ActivityManager.class);
            if (am == null) return;
            byte[] payload = snapshot.isEmpty() ? null :
                    (snapshot + "/" + at).getBytes(StandardCharsets.US_ASCII);
            // Never block app startup on an AMS call. Suppress stale work.
            synchronized (WRITE_LOCK) {
                if (snapshot.equals(attached)) am.setProcessStateSummary(payload);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Unavailable or rate limited: the exporter leaves ownership unknown.
        }
    }
}
