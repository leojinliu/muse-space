package top.niunaijun.blackbox.core.system.notification;

import android.content.Context;
import android.os.SystemClock;
import java.io.File;
import java.io.FileDescriptor;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.WeakHashMap;
import top.niunaijun.blackbox.BlackBoxCore;

/**
 * One instance per identified Muse process. Only primitive observations leave
 * the caller. No stack, descriptor, endpoint, notification or payload is queued.
 */
public final class MuseEvidence {
    private static volatile MuseEvidence current;
    private final int profile, process;
    private MuseEvidence(int profile, int process) {
        this.profile = profile;
        this.process = process;
    }

    static void identify(int profile, int process) {
        current = process > 0 && profile >= 0 ? new MuseEvidence(profile, process) : null;
    }

    // Append only. Keep notification evidence independent of lifecycle churn.
    enum Event {
        stop, sample15, sample90, sample300, sample600, sample1800, return_to_app,
        notify_unknown, notify_fcm_stack, notify_sync_stack, notify_ws_stack,
        notify_mixed_stack, cancel_one, cancel_all
    }

    private final WeakHashMap<FileDescriptor, Boolean> sockets = new WeakHashMap<>();
    private int round, connects, errors, dnsOk, dnsOther;
    private long stopped = -1, rx, tx, lastRx = -1, lastReceive = -1, lastService = -1;
    private long lastCancel = -1;
    private Event cancelKind;

    // Observe only completed calls on Internet sockets created via libcore.
    // Native/TLS paths may bypass this. Never infer inactivity from zero.
    public static void io(String op, Object fdOrFamily, Object result, boolean failed) {
        MuseEvidence e = current;
        if (e == null) return;
        try {
            if ("socket".equals(op) && fdOrFamily instanceof Integer && result instanceof FileDescriptor) {
                int family = (Integer) fdOrFamily;
                if (family == android.system.OsConstants.AF_INET || family == android.system.OsConstants.AF_INET6) {
                    synchronized (e) {
                        if (e.sockets.size() < 128) e.sockets.put((FileDescriptor) result, Boolean.TRUE);
                    }
                }
            } else if (fdOrFamily instanceof FileDescriptor) {
                switch (op) {
                    case "close": case "connect": case "recvfrom": case "sendto":
                    case "read": case "write": case "readv": case "writev":
                        e.count(op, (FileDescriptor) fdOrFamily, result, failed);
                        break;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {}
    }

    private synchronized void count(String op, FileDescriptor fd, Object result, boolean failed) {
        if ("close".equals(op)) { sockets.remove(fd); return; }
        if (sockets.isEmpty() || !sockets.containsKey(fd)) return;
        // Thrown calls include nonblocking EAGAIN/EINPROGRESS, not necessarily failures.
        if (failed) { errors++; return; }
        if ("connect".equals(op)) { connects++; return; }
        if (!(result instanceof Number)) return;
        long bytes = ((Number) result).longValue();
        if (bytes <= 0) return;
        if (op.startsWith("read") || "recvfrom".equals(op)) {
            rx += bytes;
            lastRx = SystemClock.elapsedRealtime();
        } else tx += bytes;
    }

    static void dns(int outcome) {
        MuseEvidence e = current;
        if (e != null) synchronized (e) {
            if (outcome == 0) e.dnsOk++; else e.dnsOther++;
        }
    }

    static void ingress(boolean receive) {
        MuseEvidence e = current;
        if (e != null) synchronized (e) {
            if (receive) e.lastReceive = SystemClock.elapsedRealtime();
            else e.lastService = SystemClock.elapsedRealtime();
        }
    }

    // A synchronous callback on this stack is stronger evidence than timing.
    // Generic HTTP, Firebase token work and recent RX alone never select a source.
    static Event origin(StackTraceElement[] frames) {
        int seen = 0;
        for (StackTraceElement frame : frames) {
            String c = frame.getClassName(), m = frame.getMethodName();
            if (c.equals("com.google.firebase.messaging.FirebaseMessagingService")
                    && (m.equals("dispatchMessage") || m.equals("handleMessageIntent"))
                    || c.equals("com.google.firebase.messaging.DisplayNotification")
                    && m.equals("handleNotification")) seen |= 1;
            if (c.equals("android.content.AbstractThreadedSyncAdapter$SyncThread") && m.equals("run"))
                seen |= 2;
            if (c.startsWith("okhttp3.internal.ws.RealWebSocket") && m.equals("onReadMessage")
                    || c.startsWith("org.java_websocket.") && m.equals("onWebsocketMessage"))
                seen |= 4;
        }
        switch (seen) {
            case 0: return Event.notify_unknown;
            case 1: return Event.notify_fcm_stack;
            case 2: return Event.notify_sync_stack;
            case 4: return Event.notify_ws_stack;
            default: return Event.notify_mixed_stack;
        }
    }

    static void post() {
        if (current == null) return;
        try { mark(origin(Thread.currentThread().getStackTrace())); }
        catch (RuntimeException | LinkageError ignored) { mark(Event.notify_unknown); }
    }

    static void mark(Event event) {
        MuseEvidence e = current;
        if (e != null) try { e.capture(event); } catch (RuntimeException | LinkageError ignored) {}
    }

    private static long age(long now, long then) {
        return then < 0 || now < then ? -1 : now - then;
    }

    private synchronized void capture(Event event) {
        long now = SystemClock.elapsedRealtime();
        if (event == Event.stop) {
            stopped = now;
            round++;
            rx = tx = 0;
            connects = errors = dnsOk = dnsOther = 0;
        } else if (event == Event.return_to_app && stopped < 0) return;
        if (event == Event.cancel_one || event == Event.cancel_all) {
            if (event == cancelKind && age(now, lastCancel) >= 0 && age(now, lastCancel) < 1000) return;
            cancelKind = event;
            lastCancel = now;
        } else cancelKind = null;
        boolean bg = stopped >= 0;
        long[] row = {System.currentTimeMillis(), profile, process, event.ordinal(), round,
                age(now, stopped), bg ? rx : -1, bg ? tx : -1, connects, errors, dnsOk, dnsOther,
                age(now, lastRx), age(now, lastReceive), age(now, lastService)};
        if (event == Event.return_to_app) stopped = -1;
        boolean delivery = event.ordinal() >= Event.notify_unknown.ordinal();
        NotificationChecks.WRITER.execute(() -> append(delivery, row));
    }

    private static final int WIDTH = 15;
    private static File file(Context ctx, boolean delivery) {
        return new File(ctx.getNoBackupFilesDir(), delivery ? "muse-source-v1" : "muse-background-v1");
    }

    private static void append(boolean delivery, long[] row) {
        int cap = delivery ? 24 : 40;
        ByteBuffer bytes = ByteBuffer.allocate(WIDTH * 8);
        for (long value : row) bytes.putLong(value);
        try (RandomAccessFile f = new RandomAccessFile(file(BlackBoxCore.getContext(), delivery), "rw");
             FileLock lock = NotificationChecks.writerLock(f)) {
            if (lock == null) return;
            int at = f.length() >= 4 ? f.readInt() : 0;
            if (at < 0 || at >= cap) at = 0;
            f.seek(4L + at * WIDTH * 8);
            f.write(bytes.array());
            f.seek(0);
            f.writeInt((at + 1) % cap);
        } catch (Exception | LinkageError ignored) {}
    }

    static String report(Context ctx, boolean delivery) {
        int cap = delivery ? 24 : 40;
        long now = System.currentTimeMillis();
        StringBuilder out = new StringBuilder();
        try {
            ByteBuffer f = NotificationChecks.snapshot(file(ctx, delivery), 4 + cap * WIDTH * 8);
            if (f == null || f.limit() < 4) return "";
            int next = f.getInt();
            if (next < 0 || next >= cap) return "";
            Event[] events = Event.values();
            long[] r = new long[WIDTH];
            for (int i = 1; i <= cap; i++) {
                long pos = 4L + ((next + cap - i) % cap) * WIDTH * 8;
                if (f.limit() < pos + WIDTH * 8) continue;
                f.position((int)pos);
                for (int j = 0; j < WIDTH; j++) r[j] = f.getLong();
                if (r[0] > now || r[0] <= now - 86400000L || r[1] < 0 || r[1] > 0xffffff
                        || r[2] <= 0 || r[2] > 999999 || r[3] < 0 || r[3] >= events.length) continue;
                if (out.length() == 0) out.append(delivery
                        ? "\n\nMuse source · stack hints only, ages are process-local (-1 unknown), timing is not causal"
                        : "\n\nMuse background · B per process, partial libcore observations since stop");
                out.append('\n').append(NotificationChecks.stamp(now, r[0], true))
                        .append(String.format(Locale.US, " %06x P%d B%d ", r[1], r[2], r[4]))
                        .append(events[(int)r[3]]);
                if (r[5] >= 0) out.append(" +").append(r[5]).append("ms rx/tx=").append(r[6]).append('/').append(r[7])
                        .append(" connect/throw=").append(r[8]).append('/').append(r[9])
                        .append(" dnsOk/other=").append(r[10]).append('/').append(r[11]);
                if (delivery) out.append(" ageMs(rx/RECEIVE/pushService)=").append(r[12])
                        .append('/').append(r[13]).append('/').append(r[14]);
            }
        } catch (Exception | LinkageError ignored) {}
        return out.toString();
    }
}
