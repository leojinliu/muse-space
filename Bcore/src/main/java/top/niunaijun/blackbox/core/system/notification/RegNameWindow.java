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

    private RegNameWindow() {}

    public static synchronized void open(int userId) {
        UNTIL.put(userId, SystemClock.elapsedRealtime() + WINDOW_MS);
    }

    public static synchronized boolean active(int userId) {
        Long until = UNTIL.get(userId);
        if (until == null) return false;
        if (SystemClock.elapsedRealtime() > until) {
            UNTIL.remove(userId);
            return false;
        }
        return true;
    }
}
