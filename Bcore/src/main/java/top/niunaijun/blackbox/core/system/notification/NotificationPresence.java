package top.niunaijun.blackbox.core.system.notification;

import android.annotation.TargetApi;
import android.app.NotificationManager;
import android.service.notification.StatusBarNotification;
import android.util.Pair;
import java.util.LinkedHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import static top.niunaijun.blackbox.core.system.notification.NotificationChecks.Event;

/** Best-effort evidence only. Never repost, modify, or read notification content. */
@TargetApi(23)
final class NotificationPresence {
    private final ScheduledExecutorService worker;
    private final LinkedHashMap<Pair<String,Integer>,Probe> pending = new LinkedHashMap<>();
    private boolean scheduled;

    NotificationPresence() { this(Executors.newSingleThreadScheduledExecutor()); }
    NotificationPresence(ScheduledExecutorService worker) { this.worker = worker; }

    private static final class Probe {
        final NotificationRecord state;
        final NotificationChecks.Submission request;
        final int user;
        Probe(NotificationRecord state, NotificationChecks.Submission request, int user) {
            this.state = state;
            this.request = request;
            this.user = user;
        }
    }

    // Called under the same server monitor as enqueue/cancel/clear. Limit queued work
    // to one initial batch, a missing-row retry and up to two retention samples per row. Never capture a Notification.
    void schedule(Object lock, NotificationManager manager, NotificationRecord state,
                  Pair<String,Integer> key, NotificationChecks.Submission request, int user) {
        try {
            pending.remove(key);
            pending.put(key,new Probe(state,request,user));
            if (pending.size() > 64) pending.remove(pending.keySet().iterator().next());
            if (scheduled) return;
            scheduled = true;
            worker.schedule(() -> check(lock,manager),1500,TimeUnit.MILLISECONDS);
        } catch (RuntimeException ignored) {
            pending.clear();
            scheduled = false;
            request.snapshot(user,Event.snapshot_unavailable);
        }
    }

    private void check(Object lock, NotificationManager manager) {
        LinkedHashMap<Pair<String,Integer>,Probe> batch;
        synchronized (lock) {
            scheduled = false;
            batch = new LinkedHashMap<>(pending);
            pending.clear();
        }
        sample(lock,manager,batch,false);
    }

    // Android can return from notify before the row appears. Recheck only
    // missing rows once. Never hold the server monitor across the system call.
    private void sample(Object lock, NotificationManager manager,
                        LinkedHashMap<Pair<String,Integer>,Probe> batch, boolean finalCheck) {
        LinkedHashMap<Pair<String,Integer>,Probe> missing = new LinkedHashMap<>();
        LinkedHashMap<Pair<String,Integer>,Probe> seen = new LinkedHashMap<>();
        StatusBarNotification[] rows = null;
        try { rows = manager.getActiveNotifications(); }
        catch (RuntimeException | LinkageError ignored) { }
        for (java.util.Map.Entry<Pair<String,Integer>,Probe> entry : batch.entrySet()) {
            Pair<String,Integer> key = entry.getKey();
            Probe probe = entry.getValue();
            Event result = presence(rows,key.first,key.second);
            synchronized (lock) {
                if (probe.state.timing.get(key) != probe.request) continue;
                if (result == Event.active) seen.put(key,probe);
                if (result == Event.not_active && !finalCheck) missing.put(key,probe);
                else probe.request.snapshot(probe.user,
                        finalCheck && result == Event.active ? Event.active_late : result);
            }
        }
        // Second snapshot near 10 s from the start of the batch. Replacements
        // and explicit cancels invalidate the old observation, even during IPC.
        if (!seen.isEmpty()) {
            try {
                worker.schedule(() -> retained(lock,manager,seen,false),finalCheck ? 5000 : 8500,TimeUnit.MILLISECONDS);
            } catch (RuntimeException ignored) { retained(lock,null,seen,false); }
        }
        if (missing.isEmpty()) return;
        try {
            worker.schedule(() -> sample(lock,manager,missing,true),3500,TimeUnit.MILLISECONDS);
        } catch (RuntimeException ignored) {
            synchronized (lock) {
                missing.forEach((key,probe) -> {
                    if (probe.state.timing.get(key) == probe.request)
                        probe.request.snapshot(probe.user,Event.snapshot_unavailable);
                });
            }
        }
    }

    private void retained(Object lock, NotificationManager manager,
                          LinkedHashMap<Pair<String,Integer>,Probe> seen, boolean last) {
        synchronized (lock) {
            seen.entrySet().removeIf(e -> e.getValue().state.timing.get(e.getKey()) != e.getValue().request);
        }
        if (seen.isEmpty()) return;
        StatusBarNotification[] rows = null;
        try { if (manager != null) rows = manager.getActiveNotifications(); }
        catch (RuntimeException | LinkageError ignored) { }
        LinkedHashMap<Pair<String,Integer>,Probe> follow = new LinkedHashMap<>();
        synchronized (lock) {
            for (java.util.Map.Entry<Pair<String,Integer>,Probe> entry : seen.entrySet()) {
                Pair<String,Integer> key = entry.getKey();
                Probe probe = entry.getValue();
                if (probe.state.timing.get(key) != probe.request) continue;
                Event result = presence(rows,key.first,key.second);
                if (last) {
                    probe.request.snapshot(probe.user,result == Event.active ? Event.row_present_30s :
                            result == Event.not_active ? Event.row_missing_30s : Event.row_unknown_30s);
                } else {
                    probe.request.snapshot(probe.user, result == Event.active ? Event.row_still_active :
                            result == Event.not_active ? Event.row_disappeared : Event.row_recheck_unavailable);
                    if (probe.request.stopped && result == Event.active) follow.put(key,probe);
                }
            }
        }
        // One more passive sample only for stopped posts still present near 10s.
        if (!follow.isEmpty()) {
            try { worker.schedule(() -> retained(lock,manager,follow,true),20,TimeUnit.SECONDS); }
            catch (RuntimeException rejected) { retained(lock,null,follow,true); }
        }
    }

    static Event presence(StatusBarNotification[] rows, String tag, int id) {
        if (rows == null) return Event.snapshot_unavailable;
        for (StatusBarNotification row : rows) {
            if (row != null && id == row.getId() && tag.equals(row.getTag())) return Event.active;
        }
        return Event.not_active;
    }
}
