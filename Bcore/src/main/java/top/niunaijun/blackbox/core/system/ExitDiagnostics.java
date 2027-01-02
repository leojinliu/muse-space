package top.niunaijun.blackbox.core.system;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Event;
import top.niunaijun.blackbox.proxy.ProxyManifest;

/** Runs in the host service after an exact main-process removal. Never retain
 * descriptions, traces, process names, non-signal status, PID or UID in the report. */
final class ExitDiagnostics {
    private static final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(r -> new Thread(r,"MuseExitCheck"));

    static void ended(ProcessRecord p) { ended(p,false); }
    static void providerEnded(ProcessRecord p) { ended(p,true); }

    // 1.3.65: the GMS registration slot died under its lease on device
    // (~100-200ms after reg_lease_bound). Record only the OS exit-reason
    // category (plus the coarse subreason enum) so self-exit, signal,
    // low-memory and empty-process reaping are distinguishable. Async:
    // scheduled like ended(), never blocks lease release.
    static void registrationEnded(ProcessRecord p) {
        final long end = System.currentTimeMillis();
        final long start = p.recordCreated;
        final int pid = p.pid, user = p.userId, label = p.diagnosticNumber, slot = p.bpid;
        if (Build.VERSION.SDK_INT < 30 || pid <= 0 || slot < 0) {
            NotificationChecks.process(Event.reg_exit_unknown,user,label);
            return;
        }
        try {
            worker.schedule(() -> {
                try {
                    publishRegistration(BlackBoxCore.getContext(),pid,
                            ProxyManifest.getProcessName(slot),start,end,user,label);
                } catch (RuntimeException | LinkageError unavailable) {
                    NotificationChecks.process(Event.reg_exit_unknown,user,label);
                }
            }, 1600, TimeUnit.MILLISECONDS);
        } catch (RuntimeException ignored) {
            NotificationChecks.process(Event.reg_exit_unknown,user,label);
        }
    }

    @android.annotation.TargetApi(30)
    static void publishRegistration(Context ctx,int pid,String name,long start,long end,int user,int label) {
        ApplicationExitInfo row = unique(ctx,pid,name,start,end);
        if (row == null) {
            NotificationChecks.process(Event.reg_exit_unknown,user,label);
            return;
        }
        // 1.3.66: the 1.3.65 log showed reg_exit_signal but the subreason
        // row was evicted (gms_subreason_* had no retention budget) and
        // signal/importance were never recorded, so who reaped the slot
        // stayed unknown. Record all three as reg_* categories inside
        // the reg budget. Categories only; no description or pid.
        if (Build.VERSION.SDK_INT >= 31)
            NotificationChecks.process(regSubreason(row),user,label);
        Event reason = classifyRegistration(row.getReason());
        if (reason == Event.reg_exit_signal) {
            int signal = 0;
            try { signal = row.getStatus(); } catch (RuntimeException | LinkageError ignored) {}
            NotificationChecks.process(signal == 9 ? Event.reg_signal_9 :
                    signal > 0 ? Event.reg_signal_other : Event.reg_signal_unknown,user,label);
            NotificationChecks.process(regImportance(row),user,label);
        }
        NotificationChecks.process(reason,user,label);
    }

    @android.annotation.TargetApi(30)
    static Event classifyRegistration(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_EXIT_SELF: return Event.reg_exit_self;
            case ApplicationExitInfo.REASON_SIGNALED: return Event.reg_exit_signal;
            case ApplicationExitInfo.REASON_LOW_MEMORY: return Event.reg_exit_low_memory;
            case ApplicationExitInfo.REASON_USER_REQUESTED:
            case ApplicationExitInfo.REASON_USER_STOPPED: return Event.reg_exit_user;
            case ApplicationExitInfo.REASON_CRASH: return Event.reg_exit_crash;
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return Event.reg_exit_native;
            case ApplicationExitInfo.REASON_ANR: return Event.reg_exit_anr;
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return Event.reg_exit_dependency;
            default: return reason<=0 ? Event.reg_exit_unknown : Event.reg_exit_other;
        }
    }

    private static void ended(ProcessRecord p,boolean provider) {
        final long end = System.currentTimeMillis();
        final long start = p.recordCreated;
        final int pid = p.pid, user = p.userId, label = p.diagnosticNumber, slot = p.bpid;
        if (!provider) NotificationChecks.process(Event.main_ended,user,label);
        if (Build.VERSION.SDK_INT < 30 || pid <= 0 || slot < 0) {
            NotificationChecks.process(provider ? Event.gms_exit_unknown : Event.exit_unknown,user,label);
            return;
        }
        try {
            worker.schedule(() -> {
                try {
                    if (provider) publishProvider(BlackBoxCore.getContext(),pid,ProxyManifest.getProcessName(slot),start,end,user,label);
                    else publish(BlackBoxCore.getContext(),pid,ProxyManifest.getProcessName(slot),start,end,user,label);
                } catch (RuntimeException | LinkageError unavailable) {
                    NotificationChecks.process(provider ? Event.gms_exit_unknown : Event.exit_unknown,user,label);
                }
            }, 1600, TimeUnit.MILLISECONDS);
        } catch (RuntimeException ignored) {}
    }

    // Only classify an exact OS exit. No native traces or payloads for Play services.
    @android.annotation.TargetApi(30)
    static void publishProvider(Context ctx,int pid,String name,long start,long end,int user,int label) {
        ApplicationExitInfo row = unique(ctx,pid,name,start,end);
        if (row == null) NotificationChecks.process(Event.gms_exit_row_missing,user,label);
        else if (Build.VERSION.SDK_INT >= 31) NotificationChecks.process(subreason(row),user,label);
        Event reason = row == null ? Event.exit_unknown : classify(row.getReason());
        if (reason == Event.exit_signal) {
            int signal = 0;
            try { signal = row.getStatus(); } catch (RuntimeException | LinkageError ignored) {}
            if (signal == 9) {
                // Coarse OS sample only. Do not infer low memory from a signal.
                NotificationChecks.process(Event.valueOf("gms_" + rssBand(row).name()),user,label);
            }
            NotificationChecks.signal(Event.gms_exit_signal,user,label,signal);
            if (signal == 9) {
                // This describes scheduling importance, never the killer or its motive.
                NotificationChecks.process(Event.valueOf("gms_" + importance(row).name()),user,label);
            }
        } else {
            if (reason == Event.exit_anr && row != null)
                NotificationChecks.process(row.getTimestamp()-start < 60000L ?
                        Event.gms_anr_first_minute : Event.gms_anr_later,user,label);
            NotificationChecks.process(Event.valueOf("gms_"+reason.name()),user,label);
        }
    }

    // Subreason is not exposed by every Android SDK/device. Never collect its description.
    static Event subreason(ApplicationExitInfo row) {
        try {
            int value = (Integer) ApplicationExitInfo.class.getMethod("getSubReason").invoke(row);
            if (value == 0) return Event.gms_subreason_none;
            String[] names = {"TOO_MANY_CACHED", "TOO_MANY_EMPTY", "TRIM_EMPTY", "TRIM_CACHED",
                    "EXCESSIVE_CPU", "SYSTEM_UPDATE_DONE", "KILL_ALL_FG", "KILL_ALL_BG",
                    "IMPERCEPTIBLE", "REMOVE_LRU", "ISOLATED_NOT_NEEDED", "INVALID_START",
                    "INVALID_STATE", "INVALID_PID", "INVALID_UID", "UNDELIVERED_BROADCAST",
                    "SHORT_FGS_TIMEOUT"};
            for (String name : names) {
                try {
                    int known = ApplicationExitInfo.class.getField("SUBREASON_" + name).getInt(null);
                    if (known == value) return Event.valueOf("gms_subreason_" + name.toLowerCase(java.util.Locale.ROOT));
                } catch (ReflectiveOperationException | IllegalArgumentException ignored) { }
            }
            return value < 0 ? Event.gms_subreason_unknown : Event.gms_subreason_other;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return Event.gms_subreason_unknown;
        }
    }

    @android.annotation.TargetApi(30)
    static void publish(Context ctx,int pid,String name,long start,long end,int user,int label) {
        ApplicationExitInfo row = unique(ctx,pid,name,start,end);
        Event event = row == null ? Event.exit_unknown : classify(row.getReason());
        if (event == Event.exit_signal) {
            // getStatus is a signal number only for REASON_SIGNALED. Never
            // interpret an app-defined exit code as a signal.
            int signal = 0;
            try { signal = row.getStatus(); } catch (RuntimeException | LinkageError ignored) {}
            NotificationChecks.signal(user,label,signal);
            if (signal == 9) {
                // Coarse snapshots only. Neither value identifies who sent the signal.
                // Some devices report low-memory kills only as SIGKILL.
                // This is a platform capability, never a verdict on this exit.
                Event capability = Event.lmk_report_unknown;
                try {
                    capability = ActivityManager.isLowMemoryKillReportSupported()
                            ? Event.lmk_report_supported : Event.lmk_report_unsupported;
                } catch (RuntimeException | LinkageError ignored) {}
                NotificationChecks.process(capability,user,label);
                NotificationChecks.process(importance(row),user,label);
                NotificationChecks.process(rssBand(row),user,label);
            }
        } else {
            NotificationChecks.process(event,user,label);
            if (event == Event.exit_native && Build.VERSION.SDK_INT >= 31 && row != null) {
                Event summary = Event.native_unavailable;
                Event[] where = new Event[4];
                try (java.io.InputStream trace = row.getTraceInputStream()) {
                    summary = NativeSummary.read(trace,pid,Process.myUid(),where);
                } catch (java.io.IOException | RuntimeException | LinkageError ignored) {}
                NotificationChecks.process(summary,user,label);
                for (Event detail : where) {
                    if (detail != null) NotificationChecks.process(detail,user,label);
                }
            }
        }
    }

    @android.annotation.TargetApi(30)
    // Same coarse subreason classification as subreason(), mapped into
    // the reg_* namespace so the row shares the reg retention budget.
    static Event regSubreason(ApplicationExitInfo row) {
        return Event.valueOf("reg_" + subreason(row).name().substring(4));
    }

    // Scheduling importance at exit, same bands as importance(), in the
    // reg_* namespace. Describes state, never the killer or its motive.
    private static Event regImportance(ApplicationExitInfo row) {
        int value = 0;
        try { value = row.getImportance(); } catch (RuntimeException | LinkageError ignored) {}
        return value <= 0 || value >= 1000 ? Event.reg_importance_unknown :
                value <= 100 ? Event.reg_importance_foreground :
                value <= 200 ? Event.reg_importance_visible :
                value < 400 ? Event.reg_importance_background : Event.reg_importance_cached;
    }

    private static Event rssBand(ApplicationExitInfo row) {
        long rss = 0;
        try { rss = row.getRss(); } catch (RuntimeException | LinkageError ignored) {}
        return rss <= 0 ? Event.kill_rss_unknown : rss < 256L*1024 ? Event.kill_rss_small :
                rss < 512L*1024 ? Event.kill_rss_medium : Event.kill_rss_large;
    }

    @android.annotation.TargetApi(30)
    private static Event importance(ApplicationExitInfo row) {
        int value = 0;
        try { value = row.getImportance(); } catch (RuntimeException | LinkageError ignored) {}
        return value <= 0 || value >= 1000 ? Event.kill_state_unknown :
                value <= 100 ? Event.kill_foreground : value <= 200 ? Event.kill_visible :
                value < 400 ? Event.kill_background : Event.kill_cached;
    }

    @android.annotation.TargetApi(30)
    static ApplicationExitInfo unique(Context ctx,int pid,String name,long start,long end) {
        if (end < start || pid <= 0 || name == null) return null;
        ApplicationExitInfo found = null;
        for (ApplicationExitInfo row : ctx.getSystemService(ActivityManager.class)
                .getHistoricalProcessExitReasons(ctx.getPackageName(),pid,8)) {
            long when = row.getTimestamp();
            if (row.getPid()!=pid || row.getRealUid()!=Process.myUid() ||
                    !name.equals(row.getProcessName()) || when < start ||
                    when < end-12000L || when > end+1000L) continue;
            if (found != null) return null;
            found = row;
        }
        return found;
    }

    @android.annotation.TargetApi(30)
    static Event classify(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_CRASH: return Event.exit_crash;
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return Event.exit_native;
            case ApplicationExitInfo.REASON_ANR: return Event.exit_anr;
            case ApplicationExitInfo.REASON_LOW_MEMORY: return Event.exit_memory;
            case ApplicationExitInfo.REASON_SIGNALED: return Event.exit_signal;
            case ApplicationExitInfo.REASON_USER_REQUESTED:
            case ApplicationExitInfo.REASON_USER_STOPPED: return Event.exit_user;
            case ApplicationExitInfo.REASON_EXIT_SELF: return Event.exit_self;
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return Event.exit_dependency;
            default: return reason<=0 ? Event.exit_unknown : Event.exit_other;
        }
    }
}
