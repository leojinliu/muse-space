package top.niunaijun.blackbox.core.system.notification;

import android.os.SystemClock;
import java.util.HashMap;
import java.util.Map;

/**
 * 1.3.71 server-side 120s window opened by a remapped registration bind
 * (.70: service alive in :persistent for the full lease, still no reply).
 * While open, guest-visible process-name views for that user report the
 * GMS main process name instead of :persistent. Internal process records,
 * leases and MCS duties keep the real name; only the view flips.
 */
public final class RegNameWindow {
    private static final long WINDOW_MS = 120_000L;
    private static final Map<Integer, Long> UNTIL = new HashMap<>();
    private static final java.util.Set<Integer> SPOOF_REPORTED = new java.util.HashSet<>();

    private RegNameWindow() {}

    public static synchronized void open(int userId) {
        UNTIL.put(userId, SystemClock.elapsedRealtime() + WINDOW_MS);
        SPOOF_REPORTED.remove(userId);
    }

    // 1.3.72: record the spoof probe once per window. .71 recorded on
    // every getRunningAppProcesses call inside the window, taking the
    // NotificationChecks lock on a server binder thread each time;
    // GMS polls process state during registration, so that churn is
    // needless contention on the server path.
    public static synchronized boolean markSpoofReported(int userId) {
        return SPOOF_REPORTED.add(userId);
    }

    public static synchronized boolean active(int userId) {
        Long until = UNTIL.get(userId);
        if (until == null) return false;
        if (SystemClock.elapsedRealtime() > until) {
            UNTIL.remove(userId);
            SPOOF_REPORTED.remove(userId);
            return false;
        }
        return true;
    }
}
