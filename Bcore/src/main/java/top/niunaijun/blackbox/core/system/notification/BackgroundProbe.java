package top.niunaijun.blackbox.core.system.notification;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.WeakHashMap;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client;

/** Main-thread only. Three passive samples per background transition. No alarm,
 * network access, wake lock, foreground service or reference to a stopped UI. */
public final class BackgroundProbe {
    private BackgroundProbe() {}
    private static final WeakHashMap<Object,Boolean> visible = new WeakHashMap<>();
    private static Handler main;
    private static int epoch;
    // Binder threads only read the last aggregate lifecycle transition.
    // No activity in this process yet is distinct from an observed stop.
    private static volatile int visibility;
    public static int notification(boolean cancel) {
        int state = visibility;
        NotificationChecks.client(cancel ?
                (state == 0 ? Client.notify_cancel_unknown : state > 0 ? Client.notify_cancel_started : Client.notify_cancel_stopped) :
                (state == 0 ? Client.notify_post_unknown : state > 0 ? Client.notify_post_started : Client.notify_post_stopped));
        return state;
    }

    public static void transition(Object activity, boolean started) {
        try {
            if (started) {
                visible.put(activity,Boolean.TRUE);
                visibility = 1;
                epoch++;
                if (main != null) main.removeCallbacksAndMessages(null);
                return;
            }
            if (visible.remove(activity) == null || !visible.isEmpty()) return;
            visibility = -1;
            // Let the daemon sample GMS liveness server-side; this
            // process may not survive to run its own samples.
            try { top.niunaijun.blackbox.BlackBoxCore.getBActivityManager().onGuestBackground(); }
            catch (RuntimeException | LinkageError ignored) {}
            if (main == null) main = new Handler(Looper.getMainLooper());
            int round = ++epoch;
            sample(round,15000,Client.background_15s,Client.background_delayed);
            sample(round,90000,Client.background_90s,Client.background_90s_late);
            sample(round,300000,Client.background_300s,Client.background_300s_late);
        } catch (RuntimeException | LinkageError ignored) {}
    }

    private static void sample(int round, int delay, Client event, Client delayed) {
        long due = SystemClock.elapsedRealtime() + delay;
        main.postDelayed(() -> {
            if (epoch != round || !visible.isEmpty()) return;
            long late = SystemClock.elapsedRealtime() - due;
            NotificationChecks.client(late > 5000 ? delayed : event);
        },delay);
    }
}
