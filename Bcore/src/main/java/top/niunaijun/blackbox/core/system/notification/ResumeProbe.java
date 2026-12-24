package top.niunaijun.blackbox.core.system.notification;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import java.lang.ref.WeakReference;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client;

/** One bounded check per warm restart. Queue acknowledgement does not prove a frame drew. */
public final class ResumeProbe {
    private static final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, job -> {
        Thread t = new Thread(job, "ResumeCheck");
        t.setDaemon(true);
        return t;
    });
    static {
        timer.setKeepAliveTime(8, TimeUnit.SECONDS);
        timer.allowCoreThreadTimeOut(true);
    }
    private static ResumeProbe current;
    private final WeakReference<Activity> owner;
    private Client stage = Client.restart_main_slow;
    private boolean delayed;

    private ResumeProbe(Activity a) { owner = new WeakReference<>(a); }

    public static synchronized void restart(Activity a) {
        ResumeProbe probe = new ResumeProbe(a);
        current = probe;
        NotificationChecks.client(Client.restart_begin);
        try { timer.schedule(probe::check, 3, TimeUnit.SECONDS); }
        catch (RuntimeException ignored) { current = null; }
    }
    private void check() {
        synchronized (ResumeProbe.class) {
            if (this != current || owner.get() == null) return;
            delayed = true;
            NotificationChecks.client(stage);
        }
    }
    public static synchronized void entering(Activity a) {
        if (current != null && current.owner.get() == a) current.stage = Client.resume_main_slow;
    }
    public static synchronized void returned(Activity a) {
        if (current == null || current.owner.get() != a) return;
        current.stage = Client.resume_queue_slow;
        new Handler(Looper.getMainLooper()).postDelayed(current::ack, 600);
    }
    private void ack() {
        synchronized (ResumeProbe.class) {
            if (this != current) return;
            current = null;
            if (owner.get() != null) NotificationChecks.client(delayed ? Client.resume_recovered : Client.resume_responsive);
        }
    }
    public static synchronized void cancel(Activity a) {
        if (current != null && current.owner.get() == a) current = null;
    }
}
