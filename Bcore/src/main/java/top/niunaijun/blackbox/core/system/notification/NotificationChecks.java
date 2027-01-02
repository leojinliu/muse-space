package top.niunaijun.blackbox.core.system.notification;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import top.niunaijun.blackbox.BlackBoxCore;

/** The server is the only writer. No notification contents, tags, account or profile IDs. */
public final class NotificationChecks {
    public enum Event {
        resume_bind, resume_bound, daemon_started, foreground_failed, daemon_stopped, no_profiles, process_unavailable,
        init_failed, bind_declined, bind_timeout, bind_invalid, bound, disconnected,
        container_kill_attach, container_kill_profile, container_kill_package, container_kill_cleanup,
        native_container, native_graphics, native_runtime, native_system, native_app, native_other, native_unavailable,
        space_claim, main_ended, exit_unknown, exit_crash, exit_native, exit_anr,
        exit_memory, exit_signal, exit_user, exit_self, exit_dependency, exit_other,
        binding_lost, retry_pending, retries_exhausted, process_ended, unknown_caller, app_blocked,
        active, active_late, not_active, snapshot_unavailable, channel_blocked, channel_failed, received, cancel_after_submit, submitted, submit_failed, cancelled, cleared, cancel_failed,
        native_main_thread, native_worker_thread, push_resolved, push_aux_ready, push_aux_failed,
        push_main_missing, push_aux_missing, push_queued, push_unavailable, push_no_match,
        route_main, route_aux, route_other, route_no_match, route_multiple, route_unknown, gms_installed, gms_absent,
        gms_live, gms_not_running, gms_started, gms_ended, gms_sample_live, gms_sample_idle, gms_sample_absent, gms_sample_unknown,
        gms_main_start_slots_full, gms_persistent_start_slots_full,
        gms_main_start_unavailable, gms_main_start_null, gms_main_start_mismatch, gms_main_start_dead, gms_main_start_exception, gms_main_bind_exception, gms_main_bind_invalid, gms_main_lease_exception,
        gms_persistent_start_unavailable, gms_persistent_start_null, gms_persistent_start_mismatch, gms_persistent_start_dead, gms_persistent_start_exception, gms_persistent_bind_exception, gms_persistent_bind_invalid, gms_persistent_lease_exception,
        gms_main_sample_live, gms_main_sample_idle, gms_persistent_sample_live, gms_persistent_sample_idle,
        gms_lease_requested, gms_lease_bound, gms_lease_declined, gms_lease_null, gms_lease_timeout, gms_lease_disconnected, gms_lease_failed,
        gms_alive_lt10, gms_alive_10_60, gms_alive_60_300, gms_alive_over300, gms_retry_5s, gms_retry_20s, gms_retry_60s, gms_retry_300s,
        gms_started_main, gms_started_persistent, gms_started_other, gms_ended_main, gms_ended_persistent, gms_ended_other,
        gms_exit_row_missing, gms_subreason_none, gms_subreason_unknown, gms_subreason_other,
        gms_subreason_too_many_cached, gms_subreason_too_many_empty, gms_subreason_trim_empty, gms_subreason_trim_cached,
        gms_subreason_excessive_cpu, gms_subreason_system_update_done, gms_subreason_kill_all_fg, gms_subreason_kill_all_bg,
        gms_subreason_imperceptible, gms_subreason_remove_lru, gms_subreason_isolated_not_needed, gms_subreason_invalid_start,
        gms_subreason_invalid_state, gms_subreason_invalid_pid, gms_subreason_invalid_uid, gms_subreason_undelivered_broadcast, gms_subreason_short_fgs_timeout,
        warm_serial, warm_slow,
        token_route_ready, token_route_none, token_route_other, token_route_unknown,
        token_no_match, token_ineligible, token_running, token_prepared, token_unavailable,
        token_queued, token_missing,
        provider_current, provider_rotated, provider_absent, provider_host_missing,
        provider_signer_unknown, provider_signer_mismatch, provider_source_changed,
        provider_caller_unknown, provider_caller_changed, provider_query_error,
        token_route_multiple, token_route_restricted, token_route_invalid,
        gms_exit_unknown, gms_exit_crash, gms_exit_native, gms_exit_anr, gms_exit_memory,
        gms_exit_signal, gms_exit_user, gms_exit_self, gms_exit_dependency, gms_exit_other,
        kill_foreground, kill_visible, kill_background, kill_cached, kill_state_unknown,
        kill_rss_small, kill_rss_medium, kill_rss_large, kill_rss_unknown,
        gms_cleanup, notify_caller_missing, notify_profile_mismatch, caller_profile_mismatch,
        lmk_report_supported, lmk_report_unsupported, lmk_report_unknown,
        gms_container_kill_attach, gms_container_kill_profile, gms_container_kill_package,
        gms_kill_foreground, gms_kill_visible, gms_kill_background, gms_kill_cached, gms_kill_state_unknown,
        post_main, post_worker, post_provider, post_other, post_reused_key,
        cancel_one_main, cancel_one_worker, cancel_one_provider, cancel_one_other,
        cancel_all_main, cancel_all_worker, cancel_all_provider, cancel_all_other,
        cleanup_row, group_scope_failed, group_scoped, post_timeout_short,
        gms_kill_rss_small, gms_kill_rss_medium, gms_kill_rss_large, gms_kill_rss_unknown,
        gms_anr_first_minute, gms_anr_later,
        row_still_active, row_disappeared, row_recheck_unavailable,
        channel_quiet, post_alert_once, group_alert_suppressed,
        submit_started, submit_stopped, cancel_started, cancel_stopped,
        active_query_failed, active_query_unmapped, active_query_matched,
        group_summary, group_child, message_separated, message_separation_off,
        row_present_30s, row_missing_30s, row_unknown_30s,
        message_alert_behavior_set, message_alert_behavior_failed, message_alert_rerouted,
        gms_main_start_call, gms_persistent_start_call,
        gms_main_bind_call, gms_persistent_bind_call, gms_main_bind_returned, gms_persistent_bind_returned,
        gms_main_bind_lt10, gms_persistent_bind_lt10, gms_main_bind_10_45, gms_persistent_bind_10_45, gms_main_bind_over45, gms_persistent_bind_over45,
        gms_main_attempt_stuck, gms_persistent_attempt_stuck,
        gms_main_attempt_scheduled, gms_persistent_attempt_scheduled,
        gms_main_attempt_started, gms_persistent_attempt_started,
        gms_main_attempt_stale, gms_persistent_attempt_stale,
        gms_main_attempt_rejected, gms_persistent_attempt_rejected,
        gms_main_lease_requested, gms_persistent_lease_requested, gms_main_lease_bound, gms_persistent_lease_bound, gms_main_lease_failed, gms_persistent_lease_failed,
        // 1.3.60: registration-process lease and server-side background sampling.
        reg_proc_main, reg_proc_persistent, reg_proc_other,
        reg_lease_requested, reg_lease_bound, reg_lease_declined, reg_lease_extended,
        reg_lease_timeout, reg_lease_released_reply, reg_lease_released_death, reg_lease_failed,
        bg_transition, bg_sample_15, bg_sample_90, bg_sample_300,
        bg_main_live, bg_main_idle, bg_persistent_live, bg_persistent_idle,
        bg_other_live, bg_other_idle,
        // 1.3.63: registration-lease gate probes. Append only; deduped per
        // profile in append() so repeated binds cannot flood the history.
        reg_gate_bind_known_gms, reg_gate_bind_known_other, reg_gate_bind_unknown_gms,
        reg_gate_bind_unresolved, reg_gate_bind_no_process,
        reg_gate_name_main, reg_gate_name_persistent, reg_gate_name_other, reg_gate_name_null,
        reg_gate_daemon_absent, reg_gate_keeper_absent, reg_gate_daemon_destroyed,
        reg_gate_keeper_closed, reg_gate_keeper_stopped, reg_gate_process_null,
        reg_gate_client_caller_unknown, reg_gate_client_caller_not_main,
        reg_gate_client_user_mismatch, reg_gate_client_name_invalid,
        reg_gate_client_no_gms_process, reg_gate_client_fallback_process,
        reg_gate_client_triggered,
        // 1.3.64: split unknown-action GMS binds into null vs other action,
        // so a stripped action is distinguishable from a different action.
        reg_gate_bind_null_gms, reg_gate_bind_other_gms,
        // 1.3.65: started-service hold for the registration slot and the
        // OS exit-reason category when that process dies under the lease.
        // Append only; reg_hold_/reg_exit_ share the reg retention budget.
        reg_hold_start_ok, reg_hold_start_failed,
        reg_hold_stopped, reg_hold_stop_failed,
        reg_exit_self, reg_exit_signal, reg_exit_low_memory, reg_exit_user,
        reg_exit_crash, reg_exit_native, reg_exit_anr, reg_exit_dependency,
        reg_exit_other, reg_exit_unknown,
        // 1.3.66: foreground-service hold for the registration slot (the
        // started hold still died by signal on device) and the exit
        // details that were missing from the 1.3.65 log: signal category,
        // scheduling importance and subreason, all inside the reg budget
        // (gms_subreason_* was evictable, so it never showed). Append only.
        reg_hold_fgs_ok, reg_hold_fgs_failed,
        reg_hold_fgs_stopped, reg_hold_fgs_stop_failed,
        reg_signal_9, reg_signal_other, reg_signal_unknown,
        reg_importance_foreground, reg_importance_visible,
        reg_importance_background, reg_importance_cached, reg_importance_unknown,
        reg_subreason_none, reg_subreason_unknown, reg_subreason_other,
        reg_subreason_too_many_cached, reg_subreason_too_many_empty,
        reg_subreason_trim_empty, reg_subreason_trim_cached,
        reg_subreason_excessive_cpu, reg_subreason_system_update_done,
        reg_subreason_kill_all_fg, reg_subreason_kill_all_bg,
        reg_subreason_imperceptible, reg_subreason_remove_lru,
        reg_subreason_isolated_not_needed, reg_subreason_invalid_start,
        reg_subreason_invalid_state, reg_subreason_invalid_pid,
        reg_subreason_invalid_uid, reg_subreason_undelivered_broadcast,
        reg_subreason_short_fgs_timeout,
        // 1.3.70: registration bind remapped into the long-lived GMS
        // :persistent slot (the fresh main-process slot died by SIGKILL
        // ~130ms after bind on device, bound + FGS + persistent flag
        // notwithstanding). Append only; reg_remap_ shares the reg
        // retention budget and the per-profile dedup.
        reg_remap_persistent, reg_remap_fallback_main, reg_remap_client_persistent,
        // 1.3.84: declared process name category reported by the
        // client lease trigger. .75 already leases only the
        // persistent slot for a main-name report and never creates
        // a main record here (find-only lookups); this records the
        // declared category so an extra main slot, if one ever
        // appears, can be correlated. Append only.
        reg_lease_declared_main, reg_lease_declared_persistent,
        reg_lease_declared_other,
        native_sig_segv, native_sig_abrt, native_sig_bus, native_sig_ill,
        native_sig_fpe, native_sig_trap, native_sig_other, native_sig_unknown,
        native_top_libc, native_top_runtime, native_top_graphics, native_top_container,
        native_top_app, native_top_system, native_top_other,
        native_stack_container, native_stack_graphics, native_stack_app
    }
    private static final int MAX = 160;
    static final ExecutorService WRITER = Executors.newSingleThreadExecutor();
    private static final ArrayDeque<Entry> queued = new ArrayDeque<>();
    private static boolean writing;
    // Short random labels correlate events only within a server lifetime.
    private static final java.util.Map<Integer,String> aliases = new java.util.HashMap<>();
    // Short, service-local sequence independent of caller notification IDs.
    private static int sequence;
    static synchronized Submission received(int user) {
        if (sequence >= 999999) sequence = 0;
        Submission s = new Submission(++sequence);
        record(Event.received,user,s.number);
        return s;
    }
    static final class Submission {
        final String number;
        int importance = -1;
        boolean stopped, background, quiet, separated;
        long last = android.os.SystemClock.elapsedRealtime();
        Submission(int id) { number = "N"+id; }
        private String elapsed() {
            long now = android.os.SystemClock.elapsedRealtime();
            long delta = now-last;
            last = now;
            return delta >= 0 && delta <= 86400000L ? " +" + delta + "ms" : " delay_unknown";
        }
        void submitted(int user) {
            String level = importance >= 0 && importance <= 5 ? " level" + importance : "";
            record(Event.submitted,user,number + elapsed() + level);
        }
        void snapshot(int user, Event event) {
            // Keep the cancellation clock anchored to submit.
            record(event,user,number);
        }
        void origin(int user, Event event, int process) {
            String suffix = process > 0 && process <= 999999 ? " P" + process : "";
            record(event,user,number + suffix);
        }
        void visibility(int user, boolean cancel, int state) {
            if (state == 1) snapshot(user,cancel ? Event.cancel_started : Event.submit_started);
            if (!cancel) {
                stopped = state == -1;
                // Push runs in a secondary process that never hosts an
                // activity, so its visibility stays unknown (0) forever.
                // Only a known-started UI counts as foreground.
                background = state != 1;
            }
            if (state == -1) snapshot(user,cancel ? Event.cancel_stopped : Event.submit_stopped);
        }
        void cancelled(int user) { record(Event.cancel_after_submit,user,number + elapsed()); }
    }

    private static final class Entry {
        final String alias;
        final long time;
        final String detail;
        final Event event;
        Entry(long time, Event event, String alias, String detail) { this.alias = alias; this.time = time; this.detail = detail; this.event = event; }
    }
    private static File file(Context context) {
        return new File(context.getNoBackupFilesDir(), "notification-checks-v1");
    }

    private static boolean protect(Entry e) {
        return e.detail.startsWith("N") || e.event == Event.daemon_started || e.event == Event.daemon_stopped;
    }

    private static boolean mainExit(Entry e) {
        return e.event == Event.main_ended || e.event.name().startsWith("exit_") ||
                e.event.name().startsWith("native_");
    }

    // 1.3.64: registration-lease evidence gets its own retention budget.
    // The 1.3.63 device history was full at MAX with gms_persistent_*
    // churn (112 of 160 rows; aliases change every daemon restart, so
    // per-alias dedup never fired) and reg_* rows could be evicted,
    // making their absence meaningless.
    private static boolean regEvent(Entry e) {
        String name = e.event.name();
        return name.startsWith("reg_lease_") || name.startsWith("reg_gate_") ||
                name.startsWith("reg_proc_") || name.startsWith("reg_hold_") ||
                name.startsWith("reg_exit_") || name.startsWith("reg_signal_") ||
                name.startsWith("reg_importance_") || name.startsWith("reg_subreason_") ||
                name.startsWith("reg_remap_");
    }

    private static boolean persistentEvent(Entry e) {
        return e.event.name().startsWith("gms_persistent_");
    }

    // Keep only the newest `keep` rows of one event, across aliases.
    private static void capEvent(ArrayDeque<Entry> entries, Event event, int keep) {
        int count = 0;
        for (Entry e : entries) if (e.event == event) count++;
        java.util.Iterator<Entry> it = entries.iterator();
        while (count >= keep && it.hasNext()) {
            if (it.next().event == event) { it.remove(); count--; }
        }
    }

    private static Entry oldest(ArrayDeque<Entry> entries,
            java.util.function.Predicate<Entry> match) {
        for (Entry e : entries) if (match.test(e)) return e;
        return null;
    }

    // A cancel call can succeed even when no row exists. Keep only the latest
    // request of each kind, including pending writes and history from 1.3.13.
    // Failures and delivery events retain their individual chronology.
    private static void append(ArrayDeque<Entry> entries, Entry entry) {
        // Persistent lifecycle markers: newest 4 per stage across aliases
        // (aliases rotate per daemon restart, so per-alias dedup alone
        // let them accumulate without bound).
        if (persistentEvent(entry)) capEvent(entries, entry.event, 4);
        // Daemon restart markers likewise stay bounded.
        if (entry.event == Event.daemon_started || entry.event == Event.daemon_stopped)
            capEvent(entries, entry.event, 4);
        // Gate probes repeat on every registration bind; keep only the
        // latest marker per profile and gate.
        if (entry.event.name().startsWith("reg_gate_") ||
                entry.event.name().startsWith("reg_remap_"))
            entries.removeIf(old -> old.event == entry.event && old.alias.equals(entry.alias));
        if (entry.event == Event.active_query_failed || entry.event == Event.active_query_matched ||
                entry.event == Event.active_query_unmapped)
            entries.removeIf(old -> old.event == entry.event && old.alias.equals(entry.alias) && old.detail.equals(entry.detail));
        if (entry.event == Event.cancelled || entry.event == Event.cleared || entry.event == Event.gms_cleanup ||
                entry.event == Event.resume_bound ||
                (entry.event == Event.cancel_after_submit && entry.detail.isEmpty()))
            entries.removeIf(old -> old.event == entry.event && (old.alias.isEmpty() || old.alias.equals(entry.alias)));
        if (entries.size() == MAX) {
            int reg = 0, persistent = 0, requests = 0, exits = 0;
            for (Entry e : entries) {
                if (regEvent(e)) reg++;
                else if (persistentEvent(e)) persistent++;
                else if (protect(e)) requests++;
                else if (mainExit(e)) exits++;
            }
            // Victim order keeps every budget: persistent churn above its
            // cap first, then ordinary rows, then over-budget requests /
            // exits / reg rows (reg keeps at least its newest 40), and
            // only as a last resort the oldest row of any kind.
            Entry drop = null;
            if (persistent > 40) drop = oldest(entries, NotificationChecks::persistentEvent);
            if (drop == null) drop = oldest(entries, e -> !regEvent(e) && !persistentEvent(e)
                    && !protect(e) && !mainExit(e));
            if (drop == null && requests > 40) drop = oldest(entries, NotificationChecks::protect);
            if (drop == null && exits > 12) drop = oldest(entries, NotificationChecks::mainExit);
            if (drop == null && reg > 40) drop = oldest(entries, NotificationChecks::regEvent);
            if (drop == null) drop = oldest(entries, NotificationChecks::persistentEvent);
            if (drop == null) drop = entries.peekFirst();
            entries.removeFirstOccurrence(drop);
        }
        entries.addLast(entry);
    }

    public static void process(Event event, int user, int number) {
        record(event,user,number > 0 && number <= 999999 ? "P"+number : "");
    }

    public static void signal(int user, int number, int signal) {
        signal(Event.exit_signal,user,number,signal);
    }
    public static void signal(Event kind, int user, int number, int signal) {
        if (kind != Event.exit_signal && kind != Event.gms_exit_signal) return;
        if (signal < 1 || signal > 64 || number < 1 || number > 999999) {
            process(kind,user,number);
            return;
        }
        record(kind,user,"P"+number+" S"+signal);
    }

    private static String signalDetail(String detail) {
        int at = detail.indexOf(" S");
        if (at < 0) return detail;
        int n = Integer.parseInt(detail.substring(at+2));
        String name;
        switch (n) {
            case 4: name = "SIGILL"; break;
            case 5: name = "SIGTRAP"; break;
            case 6: name = "SIGABRT"; break;
            case 7: name = "SIGBUS"; break;
            case 9: name = "SIGKILL"; break;
            case 11: name = "SIGSEGV"; break;
            case 13: name = "SIGPIPE"; break;
            case 15: name = "SIGTERM"; break;
            case 31: name = "SIGSYS"; break;
            default: name = "signal";
        }
        return detail.substring(0,at)+" "+name+"("+n+")";
    }

    public static void record(Event event) { record(event,-1); }

    public static void record(Event event, int user) { record(event,user,""); }

    private static synchronized void record(Event event, int user, String detail) {
        String alias = profileLabel(user);
        append(queued,new Entry(System.currentTimeMillis(), event,alias,detail));
        if (writing) return;
        writing = true;
        try { WRITER.execute(NotificationChecks::flush); }
        catch (RuntimeException unavailable) { writing = false; }
    }

    private static void flush() {
        while (true) {
            ArrayDeque<Entry> batch;
            synchronized (NotificationChecks.class) {
                if (queued.isEmpty()) { writing = false; return; }
                batch = new ArrayDeque<>(queued);
                queued.clear();
            }
            try {
                File path = file(BlackBoxCore.getContext());
                ArrayDeque<Entry> history = read(path);
                for (Entry entry : batch) append(history,entry);
                AtomicFile store = new AtomicFile(path);
                FileOutputStream stream = store.startWrite();
                try {
                    DataOutputStream out = new DataOutputStream(stream);
                    out.writeInt(history.size());
                    for (Entry row : history) {
                        out.writeLong(-row.time); // Negative millis distinguish new records from legacy minutes
                        out.writeUTF(row.event.name() + (row.alias.isEmpty() ? "" : "/" + row.alias) + (row.detail.isEmpty() ? "" : "/" + row.detail));
                    }
                    out.flush();
                    store.finishWrite(stream);
                } catch (Exception failure) { store.failWrite(stream); }
            } catch (Exception ignored) { /* Diagnostics are best effort. */ }
        }
    }

    private static ArrayDeque<Entry> read(File path) {
        ArrayDeque<Entry> entries = new ArrayDeque<>();
        if (path.length() > 16384) return entries;
        long now = System.currentTimeMillis();
        try (DataInputStream in = new DataInputStream(new FileInputStream(path))) {
            int count = in.readInt();
            if (count < 0 || count > MAX) return entries;
            for (int i = 0; i < count; i++) {
                long raw = in.readLong();
                if (raw == Long.MIN_VALUE || raw > now / 60000L) continue;
                long time = raw < 0 ? -raw : raw*60000L;
                String[] parts = in.readUTF().split("/",-1);
                if (parts.length > 3 || (parts.length >= 2 && !parts[1].matches("[a-f0-9]{6}"))) continue;
                String detail = parts.length == 3 ? parts[2] : "";
                boolean signal = (parts[0].equals("exit_signal") || parts[0].equals("gms_exit_signal")) &&
                        detail.matches("P[1-9][0-9]{0,5} S([1-9]|[1-5][0-9]|6[0-4])");
                if (!signal && !detail.isEmpty() && !detail.matches("P[1-9][0-9]{0,5}") && !detail.matches("N[1-9][0-9]{0,5} P[1-9][0-9]{0,5}") && !detail.matches("N[1-9][0-9]{0,5}( [+][0-9]{1,8}ms| delay_unknown)?( level[0-5])?")) continue;
                Event event = Event.valueOf(parts[0]);
                if (time >= now - 86400000L && time <= now)
                    append(entries,new Entry(time,event,parts.length == 1 ? "" : parts[1],detail));
            }
        } catch (Exception ignored) { entries.clear(); }
        return entries;
    }

    // A dead service cannot log its own missing IPC. One timestamp only,
    // independent of the server's single-writer history, no notification data.
    private static File ipcFile(Context context) {
        return new File(context.getNoBackupFilesDir(),"notification-ipc-failure");
    }

    // Guest-side timestamp only. No notification fields or user identity.
    // Separate from the server writer so even a dead binder leaves evidence.
    private static File attemptFile(Context context) {
        return new File(context.getNoBackupFilesDir(),"notification-last-attempt");
    }
    // Guest markers use a separate bounded ring. The server history remains
    // single-writer. No Binder calls, message bodies, attributes or extras.
    public enum Client {
        activity_stopped, app_check_on, app_check_off, app_check_error,
        push_receiver, push_service, notify_called, notify_ipc_error,
        push_dynamic, push_bind, push_bound, push_bind_failed, push_receiver_return, push_receiver_error,
        background_15s, background_90s, background_delayed, push_profile_blocked,
        registration_bind, registration_resolved, registration_unresolved, registration_filtered,
        registration_bind_ok, registration_bind_refused, registration_bind_error,
        registration_start, registration_broadcast, registration_response, token_event,
        background_300s, background_90s_late, background_300s_late,
        resume_delegate_restored, back_parked, back_refused, back_changed, back_yielded,
        guest_lifecycle, resume_delegate_late, resume_other_callback, resume_delegate_missed,
        back_rearmed, back_unconfirmed, registration_lookup, registration_no_receiver,
        registration_permission_ok, registration_permission_denied, registration_provider_unverified,
        registration_profile_blocked,
        back_edge_kept, back_edge_unclaimed, back_yield_tap, back_yield_direction,
        back_yield_pointer, back_yield_error, registration_provider_error,
        registration_connected, registration_null, registration_dead, registration_callback_error,
        registration_unbound, registration_route_missing,
        restart_begin, restart_main_slow, resume_main_slow, resume_queue_slow, resume_responsive,
        resume_recovered, resume_stack_slow, resume_before_focus,
        resume_first_focus, registration_wait_5s, registration_released_pending,
        gms_bind_enter, gms_bind_service, gms_bind_cached, gms_bind_ready,
        gms_bind_null, gms_bind_failed, gms_bind_shared, gms_bind_last,
        gms_bind_setup_slow, gms_bind_call_slow,
        resume_swap_pending, resume_swap_focused, resume_swap_again, resume_swap_unfocused,
        resume_focus_wait, resume_focus_ready, resume_focus_cancelled,
        back_resume_check, back_resume_ready, back_resume_mismatch,
        gms_bind_unbound, gms_bind_destroying, gms_bind_destroyed, gms_bind_retained,
        gms_bind_release_failed, gms_bind_detached, gms_bind_release_slow,
        back_system_invoked, back_edge_attempt, back_edge_cancel, back_tap_restored,
        back_tap_mismatch, back_resume_saved, registration_callback_enter,
        back_system_started, back_system_cancelled, back_attached, back_focus_lost,
        back_wait_link, back_link_lost, back_link_pending, back_link_changed,
        back_window_changed, back_guard_rejected,
        registration_release_fast, registration_release_later,
        back_focus_return, back_focus_restored, back_focus_mismatch,
        notify_post_started, notify_post_stopped, notify_post_unknown,
        notify_cancel_started, notify_cancel_stopped, notify_cancel_unknown,
        push_filtered_finished, push_filtered_unfinished, gms_filtered_finished, gms_filtered_unfinished,
        registration_reply_id_field, registration_reply_error_field, registration_reply_removed_field,
        registration_reply_unknown, registration_reply_ambiguous, registration_reply_unreadable,
        registration_unbind_client, registration_unbind_cleanup,
        registration_reply_before_release, registration_no_reply_before_release,
        gms_grace_enter, gms_grace_rebind, gms_grace_destroy,
        back_retry_loading, back_retry_cancelled,
        // Append only. Ring records store ordinals across updates.
        back_cover_kept, back_cover_restored, back_cover_unconfirmed,
        back_drop_cover, back_drop_row, back_drop_idle, back_drop_tap,
        back_drop_focus, back_drop_key, back_drop_motion, back_drop_trackball,
        back_drop_yield, back_drop_replaced, back_drop_lifecycle, back_drop_guard,
        back_drop_probe, back_drop_passive, back_drop_completed, back_drop_install,
        back_unregister_failed,
        // 1.3.60 probes. Append only.
        gms_grace_cancel_start, gms_grace_cancel_stop, gms_grace_cancel_replaced,
        gms_grace_skip_record, gms_grace_skip_started, gms_grace_skip_connected,
        gms_conn_cb_ok, gms_conn_cb_fail,
        back_resume_candidate, back_resume_reverified,
        // 1.3.63: keep-alive onBind rejection reasons (guest ring; the
        // gms_bind_ prefix routes these to the provider process number).
        gms_bind_keep_reject_init, gms_bind_keep_reject_config,
        // 1.3.64: client-side lease-trigger call and wrapper result, in the
        // guest PUSH ring so server-history churn cannot hide whether the
        // trigger call was made or how it failed. Append only.
        reg_client_trigger_call, reg_client_trigger_ok,
        reg_client_trigger_service_null, reg_client_trigger_remote_exception,
        reg_client_trigger_runtime_exception,
        // 1.3.65: started-hold rejection reasons in the slot process
        // (gms_bind_ prefix routes these to the provider number).
        gms_bind_hold_reject_init, gms_bind_hold_reject_config,
        // 1.3.66: slot-side foreground-hold start result (gms_bind_
        // prefix routes these to the provider process number).
        gms_bind_hold_fgs_ok, gms_bind_hold_fgs_failed,
        // 1.3.67: guest AMS kill/restart calls intercepted in
        // IActivityManagerProxy. The visible FGS registration slot still
        // died by SIGKILL on device, so an explicit kill is suspected.
        // gms_kill_ prefix routes these to the PUSH ring under the
        // caller's process number. Method, target, caller and outcome
        // are separate enum rows; no package names are recorded.
        // Append only.
        gms_kill_bg_processes, gms_kill_restart_package, gms_kill_force_stop,
        gms_kill_uid, gms_kill_app_process, gms_kill_app_system_exception,
        gms_kill_pids, gms_kill_process_group, gms_kill_all_bg,
        gms_kill_below_fg, gms_kill_package_processes,
        gms_kill_target_gms, gms_kill_target_muse, gms_kill_target_other,
        gms_kill_target_unknown,
        gms_kill_caller_gms, gms_kill_caller_muse, gms_kill_caller_other,
        gms_kill_swallowed, gms_kill_passed,
        // 1.3.68: delayed registration unbind in the Muse guest. The
        // registration slot still died by SIGKILL ~180ms after bind on
        // device with no AMS kill call, right after the guest unbound;
        // holding the bind open for 90s tests whether last-unbind
        // triggers GMS process cleanup. reg_unbind_ routes to the PUSH
        // ring under the Muse client number. Append only.
        reg_unbind_delayed, reg_unbind_extended, reg_unbind_released,
        reg_unbind_failed, reg_unbind_rebind_cancelled,
        // 1.3.76: guest GMS connectivity callback rewrite/arrival.
        // Registration reaches GMS but no reply returns; observe
        // whether network callbacks register and arrive. gms_conn_
        // routes to the PUSH ring under the provider number (this
        // also un-drops the older gms_conn_cb_ok/fail enums, which
        // routing previously discarded). Enum only. Append only.
        gms_conn_cb_rewrite, gms_conn_cb_arrival,
        // 1.3.77: GMS wakelock pass-through outcome. gms_wake_ routes
        // to the PUSH ring under the provider number. Enum only.
        // Append only.
        gms_wake_pass, gms_wake_swallowed,
        // 1.3.78: guest GMS checkin/MCS/GSF service bind/start and
        // swallowed-alarm categories. Registration reaches GMS but no
        // reply returns (.73 transact in/out, .77 token still unknown),
        // so observe the layers under registration. Alarm stays
        // swallowed: guest PendingIntents are not proxied, so a host
        // alarm would fire misrouted. gms_alarm_/gms_svc_ route to the
        // PUSH ring under the provider number. Enum only; no account,
        // device id, token or contents. Append only.
        gms_alarm_wakeup, gms_alarm_interval_none,
        gms_alarm_interval_short, gms_alarm_interval_long,
        gms_svc_checkin_bind, gms_svc_checkin_start,
        gms_svc_mcs_bind, gms_svc_mcs_start,
        gms_svc_gsf_bind, gms_svc_gsf_start,
        gms_svc_blocked_bind,
        // 1.3.79: blocked-bind target identification. The bloat
        // filter (GmsCore.isBlockedGmsBloatService) lists only
        // wearable/nearby/wallet/cast/car/fitness/mdm/clearcut/
        // feedback-style substrings plus vending; checkin/mcs/gcm/
        // iid are not listed, so a blocked bind is bloat by
        // construction. These enums prove it on device and fix a
        // probe leak: non-blocked svc probes required the GMS
        // provider process, but bind/start probes run in the caller
        // (often Muse) process, so checkin/MCS zero counts proved
        // nothing. Combo + caller always; pkg/action dimensions
        // only when the combo is other/unknown. Enum only; no class
        // name, account or contents. Append only.
        gms_svc_blocked_checkin, gms_svc_blocked_mcs,
        gms_svc_blocked_gsf, gms_svc_blocked_other,
        gms_svc_blocked_unknown,
        gms_svc_caller_muse, gms_svc_caller_gms, gms_svc_caller_other,
        gms_svc_pkg_gms, gms_svc_pkg_gsf, gms_svc_pkg_muse,
        gms_svc_pkg_other,
        gms_svc_action_register, gms_svc_action_checkin,
        gms_svc_action_mcs, gms_svc_action_other,
        gms_svc_action_unknown,
        // 1.3.80: GSF/checkin provider and broadcast probes. MCS
        // binds (.79) but checkin bind/start stay zero and no
        // registration reply returns. GetContentProvider routes
        // gsf/gms authorities to the HOST provider, so guest GMS
        // reads host GServices state; observe whether it asks at
        // all and what it gets back (ok/null/denied), plus any
        // checkin/MCS broadcast it sends. Enum only; never the
        // android_id, account or contents. Append only.
        gms_gsf_provider_ok, gms_gsf_provider_null,
        gms_gsf_provider_denied, gms_gsf_provider_guest,
        gms_gms_provider_ok, gms_gms_provider_null,
        gms_gms_provider_denied,
        gms_bc_checkin_send, gms_bc_mcs_send, gms_bc_gtalk_send,
        // 1.3.81: registration request field categories. The
        // REGISTER transact reaches the GMS persistent slot and
        // the bind is held 90s, yet no reply returns; GSF is
        // never queried (.80), so silent validation rejection
        // inside GMS is the suspect. Record only presence and
        // package category of the bind intent extras and of
        // the original calling-package argument (rewritten to
        // the host package before the host AMS call). Never
        // the sender id value, token or contents. The
        // Messenger message itself is not observed: that would
        // need a binder wrapper, dropped after .73. Append
        // only.
        reg_req_extras_none, reg_req_extras_some,
        reg_req_sender_present, reg_req_sender_absent,
        reg_req_app_present, reg_req_app_absent,
        reg_req_subtype_present, reg_req_subtype_absent,
        reg_req_extrapkg_muse, reg_req_extrapkg_gms,
        reg_req_extrapkg_host, reg_req_extrapkg_other,
        reg_req_extrapkg_absent,
        reg_req_intentpkg_muse, reg_req_intentpkg_gms,
        reg_req_intentpkg_host, reg_req_intentpkg_other,
        reg_req_intentpkg_absent,
        reg_req_caller_muse, reg_req_caller_gms,
        reg_req_caller_host, reg_req_caller_other,
        reg_req_caller_absent,
        // 1.3.81: which bloat-filter rule blocked a bind.
        // .79/.80 only ever showed blocked_other/pkg_other/
        // action_other, which is exactly the vending whole-
        // package rule (its package is neither gms, gsf nor
        // muse). Classify the matched rule; class name is
        // matched against the filter substrings only and
        // never recorded. Append only.
        gms_svc_rule_vending, gms_svc_rule_wearable,
        gms_svc_rule_nearby, gms_svc_rule_pay,
        gms_svc_rule_cast_car, gms_svc_rule_fitness,
        gms_svc_rule_mdm, gms_svc_rule_telemetry,
        gms_svc_rule_context_location, gms_svc_rule_kids,
        gms_svc_rule_doctor_feedback, gms_svc_rule_other,
        // 1.3.82: registration-probe self-check. .81 reg_req_*
        // showed zero on device although registration binds ran:
        // the 128-entry PUSH ring had been flooded by
        // gms_alarm_interval_none/gms_wake_pass churn and the
        // reg_req rows were evicted before export. Registration
        // events now have their own REG ring, churn events are
        // deduped, and every registration bind records hit (or
        // miss if field classification fails) so a dead probe
        // is itself visible. Append only.
        reg_req_probe_hit, reg_req_probe_miss,
        // 1.3.83: GMS network (DNS) categories and registration
        // service binder descriptor category. Messenger message
        // contents have no guest-side hook point without a binder
        // wrapper (no ART method-hook framework in tree), so only
        // the descriptor of the binder handed to Muse is recorded.
        // Hostname is classified only, never recorded. Append only.
        gms_net_dns_iid, gms_net_dns_fcm, gms_net_dns_mcs,
        gms_net_dns_google, gms_net_dns_other,
        gms_net_dns_ok, gms_net_dns_fail,
        reg_msg_descriptor_messenger, reg_msg_descriptor_other,
        reg_msg_descriptor_absent,
        // 1.3.84: identity-view consistency (Codex review
        // 2026-12-28). Creator package/UID as GMS sees them via
        // getPackageForIntentSender/getUidForIntentSender, the
        // package UID GMS gets from getPackageUid (the hook
        // rewrites an installed guest package to the host package
        // and asks the host PMS, so it can return the host UID
        // while the creator UID is the guest BUid), packages for
        // a UID, and whether creator UID and package UID match.
        // UID category guest means app-range (>=10000) and not
        // the host UID; the concrete UID is never recorded.
        // Append only.
        reg_id_creator_pkg_muse, reg_id_creator_pkg_gms,
        reg_id_creator_pkg_host, reg_id_creator_pkg_other,
        reg_id_creator_pkg_absent,
        reg_id_creator_uid_guest, reg_id_creator_uid_host,
        reg_id_creator_uid_other, reg_id_creator_uid_absent,
        reg_id_pkguid_guest, reg_id_pkguid_host,
        reg_id_pkguid_other, reg_id_pkguid_absent,
        reg_id_pkguid_error,
        reg_id_pkgsforuid_muse, reg_id_pkgsforuid_gms,
        reg_id_pkgsforuid_host, reg_id_pkgsforuid_other,
        reg_id_pkgsforuid_none,
        reg_id_match_yes, reg_id_match_no, reg_id_match_unknown,
        reg_id_binder_host, reg_id_binder_guest, reg_id_binder_other,
        reg_id_calling_buid_guest, reg_id_calling_buid_host,
        reg_id_calling_buid_other,
        // 1.3.84: DNS positive control and final-result category.
        // .83 recorded ok from result != null, which is only the
        // hook return, not DNS success. Control = a known
        // connectivity-check hostname category, proving the probe
        // fires at all; final_* separates a non-empty answer from
        // an empty/null answer and from an exception.
        gms_net_dns_control, gms_net_dns_final_ok,
        gms_net_dns_final_empty, gms_net_dns_final_error,
        // 1.3.84: registration service onBind exception category.
        // The throwable was swallowed with only a failure enum;
        // keep a safe class category. Append only.
        reg_onbind_error_security, reg_onbind_error_runtime,
        reg_onbind_error_other, back_tap_loading,
        // 1.3.86: getPackageUid guest identity fix applied/fallback.
        reg_id_pkguid_fix_applied, reg_id_pkguid_fix_fallback,
        // 1.3.87: safe registration binder wrapper. Direction,
        // oneway and code categories only; parcel never read.
        // Append only.
        reg_reply_transact_in, reg_reply_transact_out,
        reg_reply_transact_error, reg_reply_oneway,
        reg_reply_code_first, reg_reply_code_ping,
        reg_reply_code_other,
        // 1.3.88: Codex logcat analysis probes. Guest GMS replies
        // ERR_AUTHENTICATION_FAILED (-19) and Muse reports FCM
        // provider unavailable; identity source/checkin had no
        // attributable evidence. Categories only; never token,
        // android_id, fragments or hashes. Append only.
        reg_fcm_avail_ok, reg_fcm_avail_missing,
        reg_fcm_avail_disabled, reg_fcm_avail_error,
        reg_auth_failed, reg_result_success,
        reg_result_other_error, reg_result_unknown,
        reg_identity_gsf_query, reg_identity_gsf_call,
        reg_identity_settings_android_id,
        reg_identity_settings_other,
        reg_identity_settings_cache_miss,
        reg_identity_settings_cache_unknown,
        reg_identity_checkin_start, reg_identity_checkin_bind,
        reg_identity_checkin_broadcast,
        reg_identity_pair_same, reg_identity_pair_different,
        reg_identity_pair_unknown,
        // 1.3.89: vending package/signature presentation.
        // Categories only; signature values never recorded.
        reg_vending_pkg_host, reg_vending_pkg_fake,
        reg_vending_pkg_absent, reg_vending_sig_present,
        reg_vending_sig_absent, reg_vending_app_host,
        reg_vending_app_absent, reg_checksig_match,
        reg_checksig_mismatch, reg_checksig_unknown,
        // 1.3.90: GSF provider routing. Guest GSF is installed
        // per profile but its authority was forced to the host
        // provider, so guest GMS read host GServices identity
        // against its own guest checkin state (-19 auth fail).
        // Route to the guest provider; host only as fallback.
        // Categories only; values never recorded.
        reg_gsf_route_guest, reg_gsf_route_host_fallback,
        reg_gsf_route_null,
        // 1.3.91: same-process provider fell back to host, and
        // one-time guest GMS/GSF identity reset outcome per
        // profile. Categories only; values never recorded.
        reg_gsf_route_same_process,
        reg_gms_reset_done, reg_gms_reset_fail, reg_gms_reset_skip,
        // 1.3.92: checkin trigger chain. IAlarmManagerProxy.set
        // swallowed every guest alarm, so guest GMS checkin/MCS
        // alarms never fired although their PendingIntents are
        // already proxied to ProxyBroadcastReceiver/ProxyService
        // by GetIntentSender. Forward only guest GMS/GSF alarms;
        // other guests stay swallowed (wakeup churn). Job
        // schedule category for checkin jobs. Categories only.
        reg_checkin_alarm_forward, reg_checkin_alarm_fail,
        reg_checkin_alarm_swallowed_other,
        reg_checkin_job_schedule, reg_checkin_job_blocked,
        reg_checkin_job_fail, reg_checkin_alarm_fired,
        reg_checkin_job_run, reg_checkin_alarm_fired_other,
        // 1.3.93: precise target categories. The .92 labels were
        // wider than the evidence: forward counted any GMS/GSF
        // alarm, job_run any guest job, and a service-type
        // PendingIntent firing was invisible. Categories only;
        // action/class names are never recorded. Append only.
        reg_alarm_fwd_checkin, reg_alarm_fwd_mcs,
        reg_alarm_fwd_other, reg_alarm_fwd_unknown,
        reg_alarm_delay_due, reg_alarm_delay_lt1m,
        reg_alarm_delay_1_10m, reg_alarm_delay_10_60m,
        reg_alarm_delay_gt60m, reg_alarm_delay_unknown,
        reg_alarm_svc_fired_checkin, reg_alarm_svc_fired_mcs,
        reg_alarm_svc_fired_other, reg_alarm_svc_fired_unknown,
        reg_alarm_bc_fired_checkin, reg_alarm_bc_fired_mcs,
        reg_alarm_bc_fired_other, reg_alarm_bc_fired_unknown,
        reg_job_sched_checkin, reg_job_sched_mcs,
        reg_job_sched_other, reg_job_sched_unknown,
        reg_job_run_checkin, reg_job_run_mcs,
        reg_job_run_other, reg_job_run_unknown,
        // 1.3.94: passive Back checks. Append only, no page or tab identifiers.
        back_resume_retry, back_resume_recheck, back_resume_loading,
        back_resume_focus, back_resume_ime, back_resume_changed,
        back_resume_invalid, back_resume_install, back_resume_error,
        back_resume_expired,
        // 1.3.95: PendingIntent creation-time target categories
        // (guest GMS/GSF only, intent visible at GetIntentSender).
        // Append only; categories only.
        reg_pi_create_bc_checkin, reg_pi_create_bc_mcs,
        reg_pi_create_bc_other, reg_pi_create_bc_unknown,
        reg_pi_create_svc_checkin, reg_pi_create_svc_mcs,
        reg_pi_create_svc_other, reg_pi_create_svc_unknown,
        reg_pi_create_act_checkin, reg_pi_create_act_mcs,
        reg_pi_create_act_other, reg_pi_create_act_unknown,
        // 1.3.96: active guest checkin trigger outcome.
        // Append only; categories only.
        reg_checkin_trigger_sent, reg_checkin_trigger_fail,
        reg_checkin_trigger_skip,
        // 1.3.98: trigger failure reasons. .97 failed 4/4 with
        // no way to tell no-receiver from process-not-up from
        // shadow-null. Append only; categories only.
        reg_checkin_trigger_fail_no_receiver,
        reg_checkin_trigger_fail_process_not_up,
        reg_checkin_trigger_fail_shadow_null,
        reg_checkin_trigger_fail_exception,
        reg_checkin_trigger_fail_remote_exception,
        // 1.3.98: freeze/ANR probes. Trigger thread lifecycle
        // and a host main-thread heartbeat sample, so a future
        // freeze can be correlated without guessing.
        reg_checkin_trigger_thread_start,
        reg_checkin_trigger_thread_done,
        reg_checkin_heartbeat_ok, reg_checkin_heartbeat_slow,
        reg_checkin_trigger_explicit_sent,
        reg_checkin_trigger_explicit_no_component,
        background_600s, background_600s_late, background_1800s, background_1800s_late,
        reg_reply_request_forwarded, reg_reply_request_refused,
        // Append only. Android accepted a HOME request, visibility is separate.
        back_home_requested, back_home_failed,
        gms_bc_shadow_blocked, gms_bc_shadow_local
    }
    // Independent bounded journal. Only enums, process-local attempt numbers,
    // server-local profile labels and clocks. Never read token or message values.
    public static synchronized String profileLabel(int user) {
        return user < 0 ? "" : aliases.computeIfAbsent(user,
                id -> java.util.UUID.randomUUID().toString().substring(0,6));
    }
    private static volatile int traceLabel = -1;
    public static void identify(String pkg, int number, String label) {
        identify(pkg,number);
        if (label != null && label.matches("[0-9a-f]{6}")) traceLabel = Integer.parseInt(label,16);
        MuseEvidence.identify(traceLabel, clientProcess);
    }
    public static final class Registration {
        // Append only. Ordinals are persisted.
        public enum Step {
            bind, accepted, refused, failed, reused, connected, null_service, dead_service,
            callback_error, release_client, release_cleanup, binder_death,
            gms_reply_dispatch, app_reply, new_token_event, id_field, removed_field, error_field,
            gms_receive, gms_to_muse_dispatch, app_receive, app_service,
            transport_connected_signal, transport_disconnected_signal, app_dynamic,
            gms_bind, gms_release_last, gms_release_shared, release_requested, gms_reply_start,
            bind_messenger_compat, bind_token_request, bind_register, bind_other,
            start_messenger_compat, start_token_request, start_register, start_other,
            broadcast_messenger_compat, broadcast_token_request, broadcast_register, broadcast_other,
            gms_grace_enter, gms_grace_rebind, gms_grace_destroy,
            receive_other_target, receive_no_target, reply_other_target, reply_no_target,
            window_no_visible_result, window_reply_only, window_refresh_only, window_reply_and_refresh
        }
        private static final int CAP = 128, SIZE = 40;
        private static final java.util.concurrent.atomic.AtomicInteger ids = new java.util.concurrent.atomic.AtomicInteger();
        private static File journal(Context ctx) { return new File(ctx.getNoBackupFilesDir(),"registration-trace-v1"); }
        // Cumulative counters survive the 128-entry journal ring. Updated
        // only while holding the journal file lock, so every writer (GMS,
        // Muse, other guests) serializes on the same lock. Enum counts
        // only; no token, message or account data.
        static final int C_DISPATCH=0, C_RECEIVE=1, C_NEW_TOKEN=2, C_GRACE_DESTROY=3,
                C_CONN_OK=4, C_CONN_FAIL=5, C_ALARM_GMS=6, C_ALARM_MUSE=7, C_ALARM_OTHER=8,
                C_WAKE_GMS=9, C_WAKE_MUSE=10, C_WAKE_OTHER=11, C_COUNT=12;
        private static File countersFile(Context ctx) { return new File(ctx.getNoBackupFilesDir(),"registration-counters-v1"); }
        private static long countersEpoch;
        private static java.util.Map<Integer,int[]> readCounters(Context ctx) {
            java.util.Map<Integer,int[]> map = new java.util.LinkedHashMap<>();
            countersEpoch = 0;
            try (DataInputStream in = new DataInputStream(new FileInputStream(countersFile(ctx)))) {
                countersEpoch = in.readLong();
                int profiles = in.readInt();
                if (profiles < 0 || profiles > 16) return map;
                for (int i = 0; i < profiles; i++) {
                    int profile = in.readInt();
                    int[] counts = new int[C_COUNT];
                    for (int j = 0; j < C_COUNT; j++) counts[j] = in.readInt();
                    if (profile >= 0 && profile <= 0xffffff) map.put(profile, counts);
                }
            } catch (Exception | LinkageError ignored) { map.clear(); }
            return map;
        }
        // Caller must hold the journal lock.
        private static void bumpLocked(int profile, int index) {
            if (profile < 0 || index < 0 || index >= C_COUNT) return;
            try {
                Context ctx = BlackBoxCore.getContext();
                java.util.Map<Integer,int[]> map = readCounters(ctx);
                long epoch = countersEpoch > 0 ? countersEpoch : System.currentTimeMillis();
                int[] counts = map.get(profile);
                if (counts == null) {
                    if (map.size() >= 16) return;
                    counts = new int[C_COUNT];
                    map.put(profile, counts);
                }
                if (counts[index] < Integer.MAX_VALUE) counts[index]++;
                AtomicFile store = new AtomicFile(countersFile(ctx));
                FileOutputStream stream = store.startWrite();
                try {
                    DataOutputStream out = new DataOutputStream(stream);
                    out.writeLong(epoch);
                    out.writeInt(map.size());
                    for (java.util.Map.Entry<Integer,int[]> e : map.entrySet()) {
                        out.writeInt(e.getKey());
                        for (int v : e.getValue()) out.writeInt(v);
                    }
                    out.flush();
                    store.finishWrite(stream);
                } catch (Exception failure) { store.failWrite(stream); }
            } catch (Exception | LinkageError ignored) { }
        }
        private static int counterIndex(Step s) {
            switch (s) {
                case gms_to_muse_dispatch: case receive_other_target: case receive_no_target:
                    return C_DISPATCH;
                case gms_receive: return C_RECEIVE;
                case new_token_event: return C_NEW_TOKEN;
                case gms_grace_destroy: return C_GRACE_DESTROY;
                default: return -1;
            }
        }
        // Probe counters for connectivity/alarm/wakelock. Caller category
        // is resolved from the identified guest process; enum only.
        static void probe(int index) {
            final int profile = traceLabel;
            if (profile < 0) return;
            try {
                WRITER.execute(() -> {
                    try (RandomAccessFile f = new RandomAccessFile(journal(BlackBoxCore.getContext()),"rw");
                         java.nio.channels.FileLock lock = writerLock(f)) {
                        if (lock == null) return;
                        bumpLocked(profile, index);
                    } catch (Exception | LinkageError ignored) { }
                });
            } catch (RuntimeException | LinkageError ignored) { }
        }
        private final int id = ids.updateAndGet(n -> n >= 999999 ? 1 : n+1);
        private final long start = android.os.SystemClock.elapsedRealtime();
        private volatile long connected = -1;
        private static volatile Registration latest;
        // Same-process observations during the bind interval, never a match
        // to an individual request. Concurrent windows may overlap.
        private static final java.util.concurrent.atomic.AtomicLong replies = new java.util.concurrent.atomic.AtomicLong();
        private static final java.util.concurrent.atomic.AtomicLong refreshes = new java.util.concurrent.atomic.AtomicLong();
        private final long replyBase = replies.get(), refreshBase = refreshes.get();
        private final int owner = clientProcess, label = traceLabel;
        private Registration(String action) { note(Step.valueOf("bind_" + channel(action))); }
        public static synchronized Registration begin(String action) {
            if (clientProcess <= 0 || traceLabel < 0) return null;
            Registration attempt = new Registration(action);
            latest = attempt;
            return attempt;
        }
        public static void request(String action, String transport) {
            if (!"start".equals(transport) && !"broadcast".equals(transport) && !"bind".equals(transport)) return;
            Registration attempt = latest;
            long now = android.os.SystemClock.elapsedRealtime();
            int id = attempt != null && now >= attempt.start && now - attempt.start <= 60000L ? attempt.id : 0;
            appendStep(Step.valueOf(transport + "_" + channel(action)), id, -1, -1);
        }
        private static String channel(String action) {
            if ("com.google.android.gms.iid.MessengerCompat".equals(action)) return "messenger_compat";
            if ("com.google.iid.TOKEN_REQUEST".equals(action)) return "token_request";
            if ("com.google.android.c2dm.intent.REGISTER".equals(action)) return "register";
            return "other";
        }
        public void note(Step s) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (owner != clientProcess || label != traceLabel) return;
            if (s == Step.connected) connected = now;
            long at = connected;
            appendStep(s,id,now-start,at < 0 ? -1 : now-at);
            if (s == Step.release_client || s == Step.release_cleanup || s == Step.binder_death) {
                boolean reply = replyBase != replies.get(), refresh = refreshBase != refreshes.get();
                Step window = reply ? (refresh ? Step.window_reply_and_refresh : Step.window_reply_only)
                        : (refresh ? Step.window_refresh_only : Step.window_no_visible_result);
                appendStep(window, id, now-start, -1);
            }
        }
        static void signal(Step s) {
            if (s == Step.app_reply) replies.incrementAndGet();
            if (s == Step.new_token_event) refreshes.incrementAndGet();
            if (s == Step.app_receive || s == Step.app_dynamic) MuseEvidence.ingress(true);
            if (s == Step.app_service) MuseEvidence.ingress(false);
            appendStep(s,0,-1,-1);
        }
        public static void outgoing(String action, String target, boolean service) {
            if (providerProcess == 0 || action == null) return;
            boolean receive = "com.google.android.c2dm.intent.RECEIVE".equals(action);
            boolean reply = "com.google.android.c2dm.intent.REGISTRATION".equals(action);
            if (receive || reply) {
                if ("com.facebook.aura".equals(target)) {
                    if (reply) signal(service ? Step.gms_reply_start : Step.gms_reply_dispatch);
                    if (receive) signal(Step.gms_to_muse_dispatch);
                } else if (target == null || target.isEmpty()) {
                    signal(receive ? Step.receive_no_target : Step.reply_no_target);
                } else {
                    signal(receive ? Step.receive_other_target : Step.reply_other_target);
                }
            }
            if (!service && "com.google.android.gtalkservice.intent.GTALK_SERVICE_CONNECTED".equals(action))
                signal(Step.transport_connected_signal);
            if (!service && "com.google.android.gtalkservice.intent.GTALK_SERVICE_DISCONNECTED".equals(action))
                signal(Step.transport_disconnected_signal);
        }
        public static void receiver(String action, boolean dynamic) {
            if (!"com.google.android.c2dm.intent.RECEIVE".equals(action)) return;
            if (clientProcess > 0) signal(dynamic ? Step.app_dynamic : Step.app_receive);
            if (providerProcess > 0) signal(Step.gms_receive);
        }
        private static void appendStep(Step s,int id,long age,long wait) {
            final int profile = traceLabel, process = clientProcess > 0 ? clientProcess :
                    providerProcess > 0 ? providerProcess : otherProcess;
            if (profile < 0 || process == 0) return;
            long time = System.currentTimeMillis();
            try {
                WRITER.execute(() -> {
                    try (RandomAccessFile f = new RandomAccessFile(journal(BlackBoxCore.getContext()),"rw");
                         java.nio.channels.FileLock lock = writerLock(f)) {
                        if (lock == null) return;
                        bumpLocked(profile, counterIndex(s));
                        int i = f.length() >= 4 ? f.readInt() : 0;
                        if (i < 0 || i >= CAP) i = 0;
                        f.seek(4L+SIZE*i);
                        f.writeLong(0);
                        f.writeInt(profile); f.writeInt(process); f.writeInt(id); f.writeInt(s.ordinal());
                        f.writeLong(age); f.writeLong(wait);
                        f.seek(4L+SIZE*i); f.writeLong(time);
                        f.seek(0); f.writeInt((i+1)%CAP);
                    } catch (Exception | LinkageError ignored) { }
                });
            } catch (RuntimeException | LinkageError ignored) { }
        }
        private static final class Stats {
            int intoGms, dispatch, dispatchOther, dispatchNoTarget, app, dynamic, service, replies, repliesOther, repliesNoTarget, returned;
            int graceEnter, graceRebind, graceDestroy;
            long refresh, transport;
            boolean connected;
            final int[][] channels = new int[3][4];
            void count(Step s,long time) {
                int channelIndex = s.ordinal() - Step.bind_messenger_compat.ordinal();
                if (channelIndex >= 0 && channelIndex < 12) channels[channelIndex / 4][channelIndex % 4]++;
                switch(s) {
                    case gms_receive: intoGms++; break;
                    case gms_to_muse_dispatch: dispatch++; break;
                    case app_receive: app++; break;
                    case app_dynamic: dynamic++; break;
                    case app_service: service++; break;
                    case gms_reply_dispatch: case gms_reply_start: replies++; break;
                    case receive_other_target: dispatchOther++; break;
                    case receive_no_target: dispatchNoTarget++; break;
                    case reply_other_target: repliesOther++; break;
                    case reply_no_target: repliesNoTarget++; break;
                    case gms_grace_enter: graceEnter++; break;
                    case gms_grace_rebind: graceRebind++; break;
                    case gms_grace_destroy: graceDestroy++; break;
                    case app_reply: returned++; break;
                    case new_token_event: refresh=Math.max(refresh,time); break;
                    case transport_connected_signal: case transport_disconnected_signal:
                        if (time >= transport) { transport=time; connected=s==Step.transport_connected_signal; }
                        break;
                    default: break;
                }
            }
        }
        public static String report(Context ctx,long since) {
            long now = System.currentTimeMillis();
            StringBuilder rows = new StringBuilder();
            java.util.Map<Integer,Stats> byProfile = new java.util.LinkedHashMap<>();
            Step[] values = Step.values();
            try {
                java.nio.ByteBuffer f = snapshot(journal(ctx), 4 + CAP * SIZE);
                if (f == null || f.limit() < 4) return "Trace busy";
                int next = f.getInt();
                if (next < 0 || next >= CAP) return "Trace unavailable";
                for (int i=0; i<CAP; i++) {
                    long off=4L+SIZE*((next+CAP-1-i)%CAP);
                    if (off+SIZE > f.limit()) continue;
                    f.position((int)off);
                    long time=f.getLong();
                    if (time<=since || time<now-86400000L || time>now) continue;
                    int profile=f.getInt(), process=f.getInt(), id=f.getInt(), code=f.getInt();
                    long age=f.getLong(), wait=f.getLong();
                    if (profile<0 || profile>0xffffff || process<1 || process>999999 ||
                            id<0 || id>999999 || code<0 || code>=values.length) continue;
                    Step s=values[code];
                    byProfile.computeIfAbsent(profile,k -> new Stats()).count(s,time);
                    rows.append('\n').append(stamp(now,time,true)).append("  ")
                        .append(String.format(java.util.Locale.US,"%06x",profile)).append(" P").append(process);
                    if (id>0) rows.append(" R").append(id);
                    rows.append(' ').append(s.name());
                    if (age>=0) rows.append(" +").append(age).append("ms");
                    if (wait>=0 && s!=Step.connected) rows.append(" connected+").append(wait).append("ms");
                }
            } catch (FileNotFoundException empty) { /* Cumulative counters may still exist. */ }
            catch (Exception | LinkageError ignored) { return "Trace unavailable"; }
            java.util.Map<Integer,int[]> cumulative = readCounters(ctx);
            if (since > 0 && countersEpoch > 0 && since > countersEpoch) {
                // Log was cleared after these counts accumulated; restart
                // the cumulative baseline at the cutoff instead of
                // reporting pre-clear totals as new.
                try (RandomAccessFile f = new RandomAccessFile(journal(ctx),"rw");
                     java.nio.channels.FileLock lock = writerLock(f)) {
                    if (lock != null) {
                        java.util.Map<Integer,int[]> current = readCounters(ctx);
                        if (since > countersEpoch) {
                            AtomicFile store = new AtomicFile(countersFile(ctx));
                            FileOutputStream stream = store.startWrite();
                            try {
                                DataOutputStream out = new DataOutputStream(stream);
                                out.writeLong(since);
                                out.writeInt(0);
                                out.flush();
                                store.finishWrite(stream);
                                cumulative = new java.util.LinkedHashMap<>();
                            } catch (Exception failure) { store.failWrite(stream); }
                        } else cumulative = current;
                    }
                } catch (Exception | LinkageError ignored) { }
            }
            for (Integer profile : cumulative.keySet())
                byProfile.computeIfAbsent(profile,k -> new Stats());
            if (rows.length()==0 && cumulative.isEmpty()) return "No observations";
            StringBuilder out = new StringBuilder("Observed callbacks only · newest 128 events / 24h · R per process · +ms from bind")
                .append("\nwindow = same-process REGISTRATION/NEW_TOKEN during bind, may overlap, not proof of success")
                .append("\nMessenger and network ingress unknown · counts may overlap · reply intents uncorrelated")
                .append("\nStart/broadcast R is the most recent bind attempt within 60s and may be unrelated");
            for (java.util.Map.Entry<Integer,Stats> entry : byProfile.entrySet()) {
                Stats v=entry.getValue();
                out.append('\n').append(String.format(java.util.Locale.US,"%06x",entry.getKey()))
                    .append(" · token state unknown · last NEW_TOKEN ")
                    .append(v.refresh==0?"unknown":stamp(now,v.refresh,true))
                    .append("\nMCS current/reason unknown · last transport signal ")
                    .append(v.transport==0?"unknown":(v.connected?"connected ":"disconnected ")+stamp(now,v.transport,true))
                    .append("\nRECEIVE callbacks GMS ").append(v.intoGms).append(" · GMS→Muse attempts ").append(v.dispatch)
                    .append(" (other target ").append(v.dispatchOther).append(" · no target ").append(v.dispatchNoTarget).append(")")
                    .append(" · app receiver ").append(v.app).append(" · dynamic ").append(v.dynamic)
                    .append(" · service starts ").append(v.service)
                    .append("\nReply intents GMS attempts ").append(v.replies)
                    .append(" (other target ").append(v.repliesOther).append(" · no target ").append(v.repliesNoTarget).append(")")
                    .append(" · app observed ").append(v.returned)
                    .append("\nGMS grace enter/rebind/destroy = ").append(v.graceEnter).append('/')
                    .append(v.graceRebind).append('/').append(v.graceDestroy);
                int[] cum = cumulative.get(entry.getKey());
                if (cum != null) out.append("\nCumulative dispatch/receive/NEW_TOKEN/grace_destroy = ")
                    .append(cum[C_DISPATCH]).append('/').append(cum[C_RECEIVE]).append('/')
                    .append(cum[C_NEW_TOKEN]).append('/').append(cum[C_GRACE_DESTROY])
                    .append(" · conn cb ok/fail = ").append(cum[C_CONN_OK]).append('/').append(cum[C_CONN_FAIL])
                    .append(" · alarm set gms/muse/other = ").append(cum[C_ALARM_GMS]).append('/')
                    .append(cum[C_ALARM_MUSE]).append('/').append(cum[C_ALARM_OTHER])
                    .append(" · wakelock gms/muse/other = ").append(cum[C_WAKE_GMS]).append('/')
                    .append(cum[C_WAKE_MUSE]).append('/').append(cum[C_WAKE_OTHER]);
                out
                    .append("\nChannels bind mc/tr/reg/other = ");
                for (int transport=0; transport<3; transport++) {
                    if (transport > 0) out.append(transport == 1 ? " · start = " : " · broadcast = ");
                    for (int channel=0; channel<4; channel++) {
                        if (channel > 0) out.append('/');
                        out.append(v.channels[transport][channel]);
                    }
                }
            }
            return out.append('\n').append(rows).toString();
        }
    }
    private static volatile int clientProcess, providerProcess, otherProcess;
    // Independent quotas: routine binds and swipes must not evict a rare delivery.
    private enum Ring {
        GUEST("notification-guest-v1","Guest",48), PUSH("notification-push-v1","Push",128),
        BACK("notification-back-v1","Back",128), DELIVERY("notification-delivery-v1","Delivery",48),
        // 1.3.82: registration evidence gets its own ring so
        // alarm/wakelock churn in PUSH cannot evict it (.81).
        REG("notification-reg-v1","Registration",128);
        final String file, title;
        final int cap;
        Ring(String file,String title,int cap) { this.file=file; this.title=title; this.cap=cap; }
    }
    private static final long[] lastClient = new long[Client.values().length];
    public static void identify(String pkg, int process) {
        traceLabel = -1;
        MuseEvidence.identify(-1, 0);
        Registration.latest = null;
        lastReplyAt = -1;
        providerProcess = "com.google.android.gms".equals(pkg) && process > 0 && process <= 999999 ? process : 0;
        clientProcess = "com.facebook.aura".equals(pkg) && process > 0 && process <= 999999 ? process : 0;
        otherProcess = providerProcess == 0 && clientProcess == 0 && process > 0 && process <= 999999 ? process : 0;
    }
    // 1.3.60 probes: enum-only counters, never arguments or contents.
    public static void probeConnectivity(boolean ok) {
        if (providerProcess == 0) return;
        client(ok ? Client.gms_conn_cb_ok : Client.gms_conn_cb_fail);
        Registration.probe(ok ? Registration.C_CONN_OK : Registration.C_CONN_FAIL);
    }
    // 1.3.76 probes. Enum only; arguments are never stored.
    public static void probeConnRewrite() { client(Client.gms_conn_cb_rewrite); }
    public static void probeConnArrival() { client(Client.gms_conn_cb_arrival); }
    // 1.3.77 probe. Enum only; arguments are never stored.
    public static void probeWakePass(boolean pass) {
        client(pass ? Client.gms_wake_pass : Client.gms_wake_swallowed);
    }
    // 1.3.78 probes. All enum-only; arguments are classified, never
    // stored. client() writes via the async WRITER thread, so no
    // heavy lock is taken on binder/main threads.
    // Alarm type/interval categories only. RTC_WAKEUP=0,
    // ELAPSED_REALTIME_WAKEUP=2. Interval 0 = one-shot.
    public static void probeAlarmCategory(Object[] args) {
        if (providerProcess == 0 || args == null) return;
        try {
            if (args.length > 0 && args[0] instanceof Number) {
                int type = ((Number) args[0]).intValue();
                if (type == 0 || type == 2) client(Client.gms_alarm_wakeup);
            }
            long interval = -1;
            if (args.length > 3 && args[3] instanceof Number)
                interval = ((Number) args[3]).longValue();
            client(interval == 0 ? Client.gms_alarm_interval_none
                    : interval > 0 && interval < 60000L ? Client.gms_alarm_interval_short
                    : interval >= 60000L ? Client.gms_alarm_interval_long
                    : Client.gms_alarm_interval_none);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.92: checkin alarm/job outcome categories. kind:
    // 0 alarm forwarded, 1 alarm forward failed, 2 alarm
    // swallowed (non-GMS guest), 3 checkin job scheduled,
    // 4 checkin job blocked, 5 checkin job failed,
    // 6 alarm fired into guest, 7 job run in guest,
    // 8 alarm fired (non-checkin target).
    public static void probeCheckinTrigger(int kind) {
        if ((kind == 6 || kind == 7 || kind == 8)
                && clientProcess == 0 && providerProcess == 0 && otherProcess == 0) {
            writeReg(kind == 6 ? Client.reg_checkin_alarm_fired
                    : kind == 7 ? Client.reg_checkin_job_run
                    : Client.reg_checkin_alarm_fired_other, 998);
            return;
        }
        client(kind == 0 ? Client.reg_checkin_alarm_forward
                : kind == 1 ? Client.reg_checkin_alarm_fail
                : kind == 2 ? Client.reg_checkin_alarm_swallowed_other
                : kind == 3 ? Client.reg_checkin_job_schedule
                : kind == 4 ? Client.reg_checkin_job_blocked
                : kind == 5 ? Client.reg_checkin_job_fail
                : kind == 6 ? Client.reg_checkin_alarm_fired
                : kind == 7 ? Client.reg_checkin_job_run
                : Client.reg_checkin_alarm_fired_other);
    }

    // 1.3.93: target category 0 checkin, 1 mcs, 2 other,
    // 3 unknown (no action/class visible). Substring match
    // only; the strings themselves are never recorded.
    public static int targetCategory(String action, String cls) {
        String a = action == null ? "" : action.toLowerCase(java.util.Locale.US);
        String c = cls == null ? "" : cls.toLowerCase(java.util.Locale.US);
        if (a.isEmpty() && c.isEmpty()) return 3;
        if (a.contains("checkin") || c.contains("checkin")) return 0;
        if (c.contains(".mcs.") || c.contains("mcsservice")
                || c.contains(".gcm.") || c.contains("gcmservice")
                || c.contains("cloudmessaging") || c.contains("gtalk")
                || a.contains("gtalk") || a.contains("c2dm")
                || a.contains(".mcs.") || a.contains(".gcm.")) return 1;
        return 2;
    }
    // Category probe with the .92 unidentified-process fallback:
    // host slot processes (ProxyService/ProxyJobService/
    // ProxyBroadcastReceiver) may run before identify(), and
    // client() would drop the event (number == 0). Write the
    // REG ring directly as P998 there so probe-dropped and
    // never-fired stay distinguishable.
    private static void probeCategory(Client event) {
        if (clientProcess == 0 && providerProcess == 0 && otherProcess == 0) {
            writeReg(event, 998);
        } else {
            client(event);
        }
    }
    private static void probeCategoryRange(Client base, int category) {
        try {
            probeCategory(Client.values()[base.ordinal()
                    + Math.max(0, Math.min(3, category))]);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.95: persistent cumulative checkin counters. The .93
    // summary counted REG-ring entries; the ring covers only
    // minutes, so an alarm firing after its 10-60m+ delay was
    // evicted before export and fired=0 proved nothing. These
    // counters live in host no-backup storage, serialized on
    // the same journal file lock as the registration counters,
    // and survive process death and ring eviction. Global (not
    // per profile): fired events arrive in host slot processes
    // whose profile is unknown. Categories only.
    // Layout: fwd cat 0-3, svc fired 4-7, bc fired 8-11,
    // job run 12-15, svc checkin bind/start 16/17,
    // PI create bc 18-21, svc 22-25, act 26-29,
    // 1.3.96 active trigger sent/fail/skip 30/31/32,
    // 1.3.98 failure reasons 33-37.
    // Append only; older counter files read zero-filled.
    static final int CC_FWD=0, CC_SVC_FIRED=4, CC_BC_FIRED=8,
            CC_JOB_RUN=12, CC_SVC_CHECKIN_BIND=16,
            CC_SVC_CHECKIN_START=17, CC_PI_BC=18, CC_PI_SVC=22,
            CC_PI_ACT=26, CC_TRIGGER_SENT=30, CC_TRIGGER_FAIL=31,
            CC_TRIGGER_SKIP=32,
            // 1.3.98 trigger failure reasons 33-37.
            CC_TRIGGER_FAIL_NO_RECEIVER=33,
            CC_TRIGGER_FAIL_PROCESS_NOT_UP=34,
            CC_TRIGGER_FAIL_SHADOW_NULL=35,
            CC_TRIGGER_FAIL_EXCEPTION=36,
            CC_TRIGGER_FAIL_REMOTE=37,
            CC_TRIGGER_EXPLICIT_SENT=38,
            CC_TRIGGER_EXPLICIT_NO_COMPONENT=39,
            // 1.4.1 storm/daemon/wait probes 40-45.
            CC_DAEMON_DEAD=40, CC_TRIGGER_WAITING=41,
            CC_TRIGGER_PROCESS_UP=42, CC_TRIGGER_WAIT_TIMEOUT=43,
            CC_BC_LOOP_GUARD=44, CC_SVC_CHECKIN_PHENOTYPE=45,
            // 1.4.2 inventory parcel / skip reasons / activity.
            CC_INVENTORY_PARCEL_TOO_LARGE=46,
            CC_TRIGGER_SKIP_NOT_INSTALLED=47,
            CC_TRIGGER_SKIP_COOLDOWN=48,
            CC_TRIGGER_ACTIVITY_MARKER=49,
            // 1.4.3 checkin completion-layer observation
            // (observed from 1.4.3 only; zero before that means
            // not observed, not absent). GServices provider
            // op/key/result categories only, never values;
            // key names are hypotheses, unknown stays unknown.
            CC_GSF_QUERY=50, CC_GSF_WRITE=51, CC_GSF_CALL=52,
            CC_GSF_KEY_ANDROID_ID=53,
            CC_GSF_KEY_SECURITY_TOKEN=54,
            CC_GSF_KEY_CHECKIN_ENABLED=55,
            CC_GSF_KEY_CHECKIN_OTHER=56,
            CC_GSF_KEY_UNKNOWN=57,
            CC_GSF_RESULT_NULL=58, CC_GSF_RESULT_NONNULL=59,
            CC_GSF_RESULT_ERROR=60,
            CC_DNS_GOOGLE_OK=61, CC_DNS_GOOGLE_ERR=62,
            CC_DNS_CHECKIN_HOST=63,
            // 1.4.4: explicit SecretCode trigger sent/fail,
            // Settings android_id presence categories (never
            // the value), and cumulative GSF provider route
            // as positive control for the 1.4.3 gservices
            // zero (route guest/host/same/null).
            CC_SECRET_SENT=64, CC_SECRET_FAIL=65,
            CC_ANDROID_ID_PRESENT=66, CC_ANDROID_ID_ABSENT=67,
            CC_ANDROID_ID_UNKNOWN=68,
            CC_GSF_ROUTE_GUEST=69, CC_GSF_ROUTE_HOST=70,
            CC_GSF_ROUTE_SAME=71, CC_GSF_ROUTE_NULL=72,
            // 1.4.6: SecretCode fail split by reason (1.4.5
            // device log: sent/fail 0/4 with no reason
            // recorded). Categories only.
            CC_SECRET_FAIL_NO_RECEIVER=73,
            CC_SECRET_FAIL_PROCESS_NOT_UP=74,
            CC_SECRET_FAIL_SHADOW_NULL=75,
            CC_SECRET_FAIL_SECURITY=76,
            CC_SECRET_FAIL_EXCEPTION=77,
            // 1.4.7: SecretCode delivery chain stages (1.4.6
            // device log: secret sent 4/4, carrier reached
            // proxy per fired bc checkin +8, but gservices/
            // gsf/dns/pi stayed zero -- sent proves neither
            // daemon scheduling nor receiver execution).
            // carrier=proxy onReceive saw secret target;
            // daemon empty/no_process/queued/exception in
            // scheduleBroadcastReceiver; guest cnf/
            // instantiate/enter/return/throw in
            // BActivityThread.scheduleReceiver. Implicit
            // CHECKIN queued/enter/return/load_fail is the
            // positive control on the same path.
            CC_SECRET_CARRIER=78, CC_SECRET_DAEMON_EMPTY=79,
            CC_SECRET_DAEMON_NO_PROCESS=80,
            CC_SECRET_DAEMON_QUEUED=81,
            CC_SECRET_DAEMON_EXCEPTION=82,
            CC_SECRET_GUEST_CNF=83,
            CC_SECRET_GUEST_INSTANTIATE=84,
            CC_SECRET_GUEST_ENTER=85, CC_SECRET_GUEST_RETURN=86,
            CC_SECRET_GUEST_THROW=87,
            CC_IMPLICIT_DAEMON_QUEUED=88,
            CC_IMPLICIT_GUEST_ENTER=89,
            CC_IMPLICIT_GUEST_RETURN=90,
            CC_IMPLICIT_GUEST_LOAD_FAIL=91,
            // 1.4.7: Muse background presence restore A/B
            // (removed 1.3.28; 1.1.0 notifications likely
            // rode the long connection this keeps alive,
            // not FCM). applied/failed reflection outcome,
            // skipped = toggle off. Default on.
            CC_PRESENCE_APPLIED=92, CC_PRESENCE_FAILED=93,
            CC_PRESENCE_SKIPPED=94,
            // 1.4.8: presence reflection failure split by
            // reason (0 cnf, 1 no_method, 2 no_instance,
            // 3 access, 4 invoke, 5 other) + dex scan
            // candidate count. 1.4.7 exact reflection
            // failed 0/21; names never recorded.
            CC_PRESENCE_FAIL_CNF=95,
            CC_PRESENCE_FAIL_NO_METHOD=96,
            CC_PRESENCE_FAIL_NO_INSTANCE=97,
            CC_PRESENCE_FAIL_ACCESS=98,
            CC_PRESENCE_FAIL_INVOKE=99,
            CC_PRESENCE_FAIL_OTHER=100,
            CC_PRESENCE_SCAN_CANDIDATES=101,
            // Passive GMS broadcast observations; append-only persisted slots.
            CC_MCS_CONTROL=102, CC_MCS_STATE_OBSERVED=103,
            CC_MCS_CONNECTED=104, CC_MCS_DISCONNECTED=105,
            CC_MCS_CONNECTING=106, CC_MCS_UNKNOWN=107,
            CC_COUNT=108;
    private static File checkinCountersFile(Context ctx) {
        return new File(ctx.getNoBackupFilesDir(),"checkin-counters-v1");
    }
    private static long checkinCountersEpoch;
    // Caller must hold the journal lock (or accept a racy read
    // for display). Returns CC_COUNT ints, zero-filled.
    private static int[] readCheckinCounters(Context ctx) {
        int[] counts = new int[CC_COUNT];
        checkinCountersEpoch = 0;
        try (DataInputStream in = new DataInputStream(
                new FileInputStream(checkinCountersFile(ctx)))) {
            checkinCountersEpoch = in.readLong();
            int n = in.readInt();
            if (n < 0 || n > 256) { checkinCountersEpoch = 0; return counts; }
            for (int i = 0; i < n; i++) {
                int v = in.readInt();
                if (i < CC_COUNT) counts[i] = Math.max(0, v);
            }
        } catch (Exception | LinkageError ignored) {
            checkinCountersEpoch = 0;
            java.util.Arrays.fill(counts, 0);
        }
        return counts;
    }
    // Pending deltas coalesce while a flush is queued on WRITER,
    // so bursts cost one small atomic write; a process kill can
    // lose only deltas still queued (milliseconds), never
    // already-flushed counts. No sleeping on WRITER.
    private static final int[] ccPending = new int[CC_COUNT];
    private static boolean ccFlushQueued;
    static void bumpCumulative(int index) {
        if (index < 0 || index >= CC_COUNT) return;
        synchronized (ccPending) {
            if (ccPending[index] < Integer.MAX_VALUE) ccPending[index]++;
            if (ccFlushQueued) return;
            ccFlushQueued = true;
        }
        try {
            WRITER.execute(() -> {
                int[] delta;
                synchronized (ccPending) {
                    delta = ccPending.clone();
                    java.util.Arrays.fill(ccPending, 0);
                    ccFlushQueued = false;
                }
                try {
                    Context ctx = BlackBoxCore.getContext();
                    try (RandomAccessFile f = new RandomAccessFile(
                            Registration.journal(ctx),"rw");
                         java.nio.channels.FileLock lock = writerLock(f)) {
                        if (lock == null) return;
                        int[] counts = readCheckinCounters(ctx);
                        long epoch = checkinCountersEpoch > 0
                                ? checkinCountersEpoch
                                : System.currentTimeMillis();
                        for (int i = 0; i < CC_COUNT; i++)
                            counts[i] = (int) Math.min(Integer.MAX_VALUE,
                                    (long) counts[i] + delta[i]);
                        AtomicFile store = new AtomicFile(
                                checkinCountersFile(ctx));
                        FileOutputStream stream = store.startWrite();
                        try {
                            DataOutputStream out = new DataOutputStream(stream);
                            out.writeLong(epoch);
                            out.writeInt(CC_COUNT);
                            for (int v : counts) out.writeInt(v);
                            out.flush();
                            store.finishWrite(stream);
                        } catch (Exception failure) {
                            store.failWrite(stream);
                        }
                    }
                } catch (Exception | LinkageError ignored) { }
            });
        } catch (RuntimeException | LinkageError ignored) {
            synchronized (ccPending) { ccFlushQueued = false; }
        }
    }
    private static int ccCategory(int category) {
        return Math.max(0, Math.min(3, category));
    }
    // 1.3.95: guest GMS/GSF PendingIntent creation, classified
    // while the original intent is directly visible (the .93
    // forward-time reflection read all unknown on device).
    // type: 1 broadcast, 2/3 activity, 4/5 service.
    public static void probePendingIntentCreate(int type,
            String action, String cls) {
        int category = targetCategory(action, cls);
        int base = type == 1 ? CC_PI_BC
                : type == 4 || type == 5 ? CC_PI_SVC
                : type == 2 || type == 3 ? CC_PI_ACT : -1;
        if (base < 0) return;
        bumpCumulative(base + ccCategory(category));
        probeCategoryRange(type == 1 ? Client.reg_pi_create_bc_checkin
                : type == 4 || type == 5 ? Client.reg_pi_create_svc_checkin
                : Client.reg_pi_create_act_checkin, category);
    }
    // 1.3.93: forwarded GMS/GSF alarm target + trigger delay.
    // IAlarmManager.set arg layout varies by API level, so parse
    // by type: first Integer is the alarm type, first Long the
    // trigger time, the PendingIntent carries the target. The
    // shadow intent keeps the original action and embeds the
    // original intent as _B_|_P_target_ (service/activity) or
    // _B_|_target_ (broadcast). Read-only; alarm untouched.
    public static void probeAlarmForward(Object[] args) {
        int category = 3;
        int delay = 5;
        try {
            Integer type = null;
            Long trigger = null;
            android.app.PendingIntent operation = null;
            if (args != null) {
                for (Object arg : args) {
                    if (type == null && arg instanceof Integer) type = (Integer) arg;
                    else if (trigger == null && arg instanceof Long) trigger = (Long) arg;
                    else if (operation == null
                            && arg instanceof android.app.PendingIntent)
                        operation = (android.app.PendingIntent) arg;
                }
            }
            android.content.Intent target = pendingIntentTarget(operation);
            if (target != null) {
                category = targetCategory(target.getAction(),
                        target.getComponent() == null ? null
                                : target.getComponent().getClassName());
            }
            if (type != null && trigger != null) {
                long now = type == 0 || type == 1
                        ? System.currentTimeMillis()
                        : type == 2 || type == 3
                                ? android.os.SystemClock.elapsedRealtime()
                                : -1;
                if (now >= 0) {
                    long wait = trigger - now;
                    delay = wait <= 0 ? 0
                            : wait < 60000L ? 1
                            : wait < 600000L ? 2
                            : wait < 3600000L ? 3 : 4;
                }
            }
        } catch (Throwable ignored) { }
        bumpCumulative(CC_FWD + ccCategory(category));
        probeCategoryRange(Client.reg_alarm_fwd_checkin, category);
        try {
            probeCategory(Client.values()[Client.reg_alarm_delay_due.ordinal()
                    + Math.max(0, Math.min(5, delay))]);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    private static android.content.Intent pendingIntentTarget(
            android.app.PendingIntent operation) {
        if (operation == null) return null;
        android.content.Intent intent = null;
        try {
            java.lang.reflect.Method getIntent =
                    operation.getClass().getMethod("getIntent");
            Object value = getIntent.invoke(operation);
            if (value instanceof android.content.Intent)
                intent = (android.content.Intent) value;
        } catch (Throwable ignored) { }
        if (intent == null) {
            try {
                java.lang.reflect.Field field =
                        operation.getClass().getDeclaredField("mIntent");
                field.setAccessible(true);
                Object value = field.get(operation);
                if (value instanceof android.content.Intent)
                    intent = (android.content.Intent) value;
            } catch (Throwable ignored) { }
        }
        if (intent == null) return null;
        try {
            android.os.Bundle extras = intent.getExtras();
            if (extras != null) {
                for (String key : new String[]{"_B_|_P_target_", "_B_|_target_"}) {
                    Object nested = extras.get(key);
                    if (nested instanceof android.content.Intent)
                        return (android.content.Intent) nested;
                }
            }
        } catch (Throwable ignored) { }
        return intent;
    }
    // 1.3.93: service-type PendingIntent fired into guest
    // (ProxyService pending branch). Invisible to the .92
    // broadcast-only fired probe.
    public static void probeAlarmServiceFired(String action, String cls) {
        int category = targetCategory(action, cls);
        bumpCumulative(CC_SVC_FIRED + ccCategory(category));
        probeCategoryRange(Client.reg_alarm_svc_fired_checkin, category);
    }
    // 1.3.93: broadcast-type PendingIntent fired into guest,
    // precise category alongside the .92 fired/fired_other.
    public static void probeAlarmBroadcastFired(String action, String cls) {
        int category = targetCategory(action, cls);
        bumpCumulative(CC_BC_FIRED + ccCategory(category));
        probeCategoryRange(Client.reg_alarm_bc_fired_checkin, category);
    }
    // 1.3.93: job successfully scheduled, by target category.
    public static void probeJobScheduled(String cls) {
        probeCategoryRange(Client.reg_job_sched_checkin,
                targetCategory(null, cls));
    }
    // 1.3.93: proxied guest job ran, by target category
    // (unknown when the job record cannot be resolved).
    public static void probeJobRun(String cls) {
        int category = targetCategory(null, cls);
        bumpCumulative(CC_JOB_RUN + ccCategory(category));
        probeCategoryRange(Client.reg_job_run_checkin, category);
    }
    // 1.3.96: active guest checkin trigger outcome.
    // kind: 0 sent, 1 fail (no receiver / process never up /
    // send error), 2 skip (throttled or GMS/GSF not installed).
    public static void probeCheckinTriggerResult(int kind) {
        bumpCumulative(kind == 0 ? CC_TRIGGER_SENT
                : kind == 1 ? CC_TRIGGER_FAIL : CC_TRIGGER_SKIP);
        probeCategory(kind == 0 ? Client.reg_checkin_trigger_sent
                : kind == 1 ? Client.reg_checkin_trigger_fail
                : Client.reg_checkin_trigger_skip);
    }
    // 1.3.98: failure reason 0 no_receiver, 1 process_not_up,
    // 2 shadow_null, 3 exception, 4 remote_exception. Also
    // bumps the aggregate fail counter so .96/.97 totals stay
    // comparable.
    public static void probeCheckinTriggerFail(int reason) {
        int r = Math.max(0, Math.min(4, reason));
        bumpCumulative(CC_TRIGGER_FAIL);
        bumpCumulative(CC_TRIGGER_FAIL_NO_RECEIVER + r);
        probeCategory(Client.reg_checkin_trigger_fail);
        probeCategory(Client.values()[
                Client.reg_checkin_trigger_fail_no_receiver.ordinal() + r]);
    }
    public static void probeCheckinTriggerExplicit(boolean sent) {
        bumpCumulative(sent ? CC_TRIGGER_EXPLICIT_SENT
                : CC_TRIGGER_EXPLICIT_NO_COMPONENT);
        probeCategory(sent ? Client.reg_checkin_trigger_explicit_sent
                : Client.reg_checkin_trigger_explicit_no_component);
    }
    // 1.4.1: daemon binder death (DeadObjectException in
    // trigger/inventory), trigger process-wait states, and
    // dynamic re-broadcast loop-guard suppressions.
    public static void probeDaemonDead() {
        bumpCumulative(CC_DAEMON_DEAD);
    }
    // 1.4.2: DeadObjectException on a large-reply query while
    // the binder still pings alive = reply parcel too large,
    // not daemon death. Counted apart from daemon_dead.
    public static void probeInventoryParcelTooLarge() {
        bumpCumulative(CC_INVENTORY_PARCEL_TOO_LARGE);
    }
    public static void probeTriggerSkipReason(boolean notInstalled) {
        bumpCumulative(notInstalled
                ? CC_TRIGGER_SKIP_NOT_INSTALLED
                : CC_TRIGGER_SKIP_COOLDOWN);
    }
    public static void probeTriggerActivityMarker() {
        bumpCumulative(CC_TRIGGER_ACTIVITY_MARKER);
    }
    // 1.4.3: GServices provider activity categories from
    // ContentProviderStub. op: 0 query, 1 write
    // (insert/update/delete/bulkInsert), 2 call. keyCat:
    // 0 android_id, 1 security_token, 2 checkin_enabled,
    // 3 other checkin key, 4 unknown/unrecognized.
    // result: 0 null, 1 non-null, 2 error/safe-default.
    // Categories only; no key values, selections, or cursor
    // contents are read (cursor inspection at the
    // IContentProvider layer is not disturbance-free).
    // Zero means not observed through this proxy, not absent:
    // same-process, cached, batched, or native paths bypass it.
    public static void probeGservicesProvider(int op, int keyCat,
            int result) {
        bumpCumulative(op == 0 ? CC_GSF_QUERY
                : op == 1 ? CC_GSF_WRITE : CC_GSF_CALL);
        bumpCumulative(CC_GSF_KEY_ANDROID_ID
                + Math.max(0, Math.min(4, keyCat)));
        bumpCumulative(result == 0 ? CC_GSF_RESULT_NULL
                : result == 1 ? CC_GSF_RESULT_NONNULL
                : CC_GSF_RESULT_ERROR);
    }
    // 1.4.4: explicit SecretCode trigger outcome, counted
    // apart from implicit CHECKIN sent. Sent proves the
    // broadcast entered the guest send path, not delivery
    // or checkin completion.
    public static void probeSecretCodeTrigger(boolean sent) {
        bumpCumulative(sent ? CC_SECRET_SENT : CC_SECRET_FAIL);
    }
    // 1.4.6: SecretCode fail reason category:
    // 0 no_receiver, 1 process_not_up, 2 shadow_null,
    // 3 security_exception, 4 other exception.
    public static void probeSecretCodeFailReason(int reason) {
        bumpCumulative(CC_SECRET_FAIL_NO_RECEIVER
                + Math.max(0, Math.min(4, reason)));
    }
    // 1.4.7: delivery stage for the checkin triggers.
    // stage: 0 carrier at proxy, 1 daemon resolves empty,
    // 2 daemon process missing, 3 daemon queued into guest,
    // 4 daemon exception, 5 guest class-not-found,
    // 6 guest instantiate fail, 7 guest onReceive enter,
    // 8 guest onReceive return, 9 guest onReceive throw.
    // Secret classified by exact SECRET_CODE action or
    // SecretCode component; implicit by exact CHECKIN
    // action (control, stages 3/7/8/5-6 only). Categories
    // only; action/class strings never recorded.
    public static void probeCheckinDelivery(String action,
            String cls, int stage) {
        boolean secret = "android.provider.Telephony.SECRET_CODE"
                .equals(action)
                || (cls != null && cls.contains("SecretCode"));
        if (secret) {
            if (stage >= 0 && stage <= 9)
                bumpCumulative(CC_SECRET_CARRIER + stage);
            return;
        }
        if (!"android.server.checkin.CHECKIN".equals(action))
            return;
        if (stage == 3) bumpCumulative(CC_IMPLICIT_DAEMON_QUEUED);
        else if (stage == 7) bumpCumulative(CC_IMPLICIT_GUEST_ENTER);
        else if (stage == 8) bumpCumulative(CC_IMPLICIT_GUEST_RETURN);
        else if (stage == 5 || stage == 6)
            bumpCumulative(CC_IMPLICIT_GUEST_LOAD_FAIL);
    }
    // 1.4.4: Settings android_id read presence only:
    // 0 present (non-empty), 1 absent (null/empty/zero),
    // 2 unknown (query path / unreadable result). The
    // value itself is never recorded.
    public static void probeAndroidIdPresence(int kind) {
        bumpCumulative(kind == 0 ? CC_ANDROID_ID_PRESENT
                : kind == 1 ? CC_ANDROID_ID_ABSENT
                : CC_ANDROID_ID_UNKNOWN);
    }
    // 1.4.7: presence mark outcome. kind: 0 applied,
    // 1 reflection failed, 2 skipped (toggle off).
    public static void probePresence(int kind) {
        bumpCumulative(kind == 0 ? CC_PRESENCE_APPLIED
                : kind == 1 ? CC_PRESENCE_FAILED
                : CC_PRESENCE_SKIPPED);
    }
    // 1.4.8: presence failure reason category only:
    // 0 cnf, 1 no_method, 2 no_instance, 3 access,
    // 4 invoke, 5 other.
    public static void probePresenceFail(int reason) {
        bumpCumulative(CC_PRESENCE_FAIL_CNF
                + Math.max(0, Math.min(5, reason)));
    }
    // 1.4.8: dex scan candidate count (names stay
    // in-process, only the count is recorded).
    public static void probePresenceScan(int candidates) {
        for (int i = 0; i < Math.max(0, candidates); i++)
            bumpCumulative(CC_PRESENCE_SCAN_CANDIDATES);
    }
    // 1.6.7: fixed-size, global cumulative state observations, separate from
    // notification/checkin counters. Latest successful sample includes its
    // existing opaque profile label and wall time; failures never erase it.
    // No guest objects stored.
    private static File museLifecycleFile(Context ctx) {
        return new File(ctx.getNoBackupFilesDir(), "muse-lifecycle-state-v1");
    }
    private static final class MuseLifecycleSnapshot {
        int pattern = -1, profile = -1;
        long sampledAt, samples;
        final long[] failures = new long[7];
        long dispatchOk, dispatchSkippedOff;
        final long[] dispatchFailures = new long[6];
    }
    // Caller holds the journal lock: AtomicFile.openRead may recover a backup.
    private static MuseLifecycleSnapshot readMuseLifecycle(Context ctx) {
        try (DataInputStream in = new DataInputStream(
                new AtomicFile(museLifecycleFile(ctx)).openRead())) {
            int version = in.readInt();
            if (version != 1 && version != 2) return new MuseLifecycleSnapshot();
            MuseLifecycleSnapshot state = new MuseLifecycleSnapshot();
            state.pattern = in.readInt();
            state.profile = in.readInt();
            state.sampledAt = in.readLong();
            state.samples = in.readLong();
            if (state.pattern < -1 || state.pattern > 255
                    || state.profile < -1 || state.profile > 0xffffff
                    || state.sampledAt < 0 || state.samples < 0)
                return new MuseLifecycleSnapshot();
            for (int i = 0; i < state.failures.length; i++)
                state.failures[i] = Math.max(0, in.readLong());
            // 1.6.8: retain 1.6.7 samples on upgrade; dispatch counts start at zero.
            if (version == 2) {
                state.dispatchOk = Math.max(0, in.readLong());
                state.dispatchSkippedOff = Math.max(0, in.readLong());
                for (int i = 0; i < state.dispatchFailures.length; i++)
                    state.dispatchFailures[i] = Math.max(0, in.readLong());
            }
            return state;
        } catch (Throwable ignored) { return new MuseLifecycleSnapshot(); }
    }
    private static long incrementMuseLifecycle(long count) {
        return count == Long.MAX_VALUE ? count : count + 1;
    }
    // pattern: 0..255 success (A00 is bit 7), -1 failure. reason: -1 success,
    // 0 cnf, 1 no_method, 2 null_conn, 3 null_state, 4 access, 5 invoke, 6 other.
    // dispatchReason: -3 no sample, -2 toggle off, -1 ok; failures:
    // 0 cnf, 1 no_method/signature, 2 null_engine, 3 access, 4 invoke, 5 other.
    public static void recordMuseLifecycleState(int pattern, int reason, int dispatchReason) {
        try {
            if (!((pattern >= 0 && pattern <= 255 && reason == -1
                        && dispatchReason >= -2 && dispatchReason < 6)
                    || (pattern == -1 && reason >= 0 && reason < 7
                        && dispatchReason == -3))) return;
            final int profile = traceLabel;
            final long sampledAt = System.currentTimeMillis();
            WRITER.execute(() -> {
                try {
                    Context ctx = BlackBoxCore.getContext();
                    try (RandomAccessFile f = new RandomAccessFile(
                            Registration.journal(ctx), "rw");
                         java.nio.channels.FileLock lock = writerLock(f)) {
                        if (lock == null) return;
                        MuseLifecycleSnapshot state = readMuseLifecycle(ctx);
                        if (reason == -1) {
                            state.samples = incrementMuseLifecycle(state.samples);
                            if (sampledAt >= state.sampledAt) {
                                state.pattern = pattern;
                                state.profile = profile;
                                state.sampledAt = sampledAt;
                            }
                        } else state.failures[reason] = incrementMuseLifecycle(state.failures[reason]);
                        if (dispatchReason == -1)
                            state.dispatchOk = incrementMuseLifecycle(state.dispatchOk);
                        else if (dispatchReason == -2)
                            state.dispatchSkippedOff = incrementMuseLifecycle(state.dispatchSkippedOff);
                        else if (dispatchReason >= 0)
                            state.dispatchFailures[dispatchReason] = incrementMuseLifecycle(
                                    state.dispatchFailures[dispatchReason]);
                        AtomicFile store = new AtomicFile(museLifecycleFile(ctx));
                        FileOutputStream stream = store.startWrite();
                        try {
                            DataOutputStream out = new DataOutputStream(stream);
                            out.writeInt(2);
                            out.writeInt(state.pattern);
                            out.writeInt(state.profile);
                            out.writeLong(state.sampledAt);
                            out.writeLong(state.samples);
                            for (long count : state.failures) out.writeLong(count);
                            out.writeLong(state.dispatchOk);
                            out.writeLong(state.dispatchSkippedOff);
                            for (long count : state.dispatchFailures) out.writeLong(count);
                            out.flush();
                            store.finishWrite(stream);
                        } catch (Throwable failure) { store.failWrite(stream); }
                    }
                } catch (Throwable ignored) { }
            });
        } catch (Throwable ignored) { }
    }
    private static String museLifecycleForSummary(Context ctx) {
        MuseLifecycleSnapshot state;
        // Do not recover an AtomicFile backup while another process writes it.
        try (RandomAccessFile f = new RandomAccessFile(Registration.journal(ctx), "rw");
             java.nio.channels.FileLock lock = writerLock(f)) {
            if (lock == null) return "lifecycle_state_v1 busy\n";
            state = readMuseLifecycle(ctx);
        } catch (Throwable ignored) { return "lifecycle_state_v1 unavailable\n"; }
        StringBuilder bits = new StringBuilder(8);
        for (int bit = 7; bit >= 0; bit--)
            bits.append(state.pattern < 0 ? '-' : ((state.pattern >> bit) & 1) == 0 ? '0' : '1');
        StringBuilder text = new StringBuilder("lifecycle_state_v1 global samples=")
                .append(state.samples).append(" latest_profile=")
                .append(state.profile < 0 ? "unknown"
                        : String.format(java.util.Locale.US, "%06x", state.profile))
                .append(" A00-A07=").append(bits).append(" sampled_ms=").append(state.sampledAt)
                .append("\nlifecycle_fail cnf/no_method/null_conn/null_state/access/invoke/other=");
        for (int i = 0; i < state.failures.length; i++) {
            if (i > 0) text.append('/');
            text.append(state.failures[i]);
        }
        text.append("\nlifecycle_dispatch_v1 global ok/skipped_off=")
                .append(state.dispatchOk).append('/').append(state.dispatchSkippedOff)
                .append("\nlifecycle_dispatch_fail cnf/no_method/null_engine/access/invoke/other=");
        for (int i = 0; i < state.dispatchFailures.length; i++) {
            if (i > 0) text.append('/');
            text.append(state.dispatchFailures[i]);
        }
        return text.append('\n').toString();
    }
    // 1.4.9: presence candidate class/method names for
    // diagnostics (1.4.8 scan found 24 candidates, none
    // matched, names never recorded). Names/signatures
    // only -- no field values, no user data. One shared
    // file, compare-and-replace under the journal lock
    // so multiple profiles dedupe to a single copy; a
    // partial report (complete=0) never overwrites a
    // complete one. Private no-backup storage, shown
    // only in the diagnostic export.
    private static File presenceCandidatesFile(Context ctx) {
        return new File(ctx.getNoBackupFilesDir(),
                "presence-candidates-v1");
    }
    // 1.5.8: producer, storage and summary share one UTF-8 budget.
    // 1.9.14 adds 24k for reference probes without reducing the existing 60k.
    public static final int PRESENCE_CANDIDATE_MAX_BYTES = 128000;

    // 1.6.1: only positive counts on scan summary lines are DEX evidence.
    // A marker, source denominator, class count or error count is not evidence.
    // Match digits without integer conversion so large counts cannot overflow.
    private static final java.util.regex.Pattern PRESENCE_SCAN_EVIDENCE =
            java.util.regex.Pattern.compile(
                    "(?m)^(?:method_scan(?: [^\\r\\n]*)? (?:sources=0*[1-9][0-9]*/[0-9]+|dex_parsed=0*[1-9][0-9]*)"
                    + "|caller_xref(?: [^\\r\\n]*)? hits=0*[1-9][0-9]*"
                    + "|string_xref lease_entry_v1(?: [^\\r\\n]*)? hits=0*[1-9][0-9]*"
                    + "|field_reads_6yp_v[12] hits=0*[1-9][0-9]*"
                    + "|method_dump(?: [^\\r\\n]*)? found=0*[1-9][0-9]*)(?=[ \\t\\r\\n]|$)");

    private static final java.util.regex.Pattern FIELD_READ_EVIDENCE =
            java.util.regex.Pattern.compile(
                    "(?m)^field_reads_6yp_v[12] hits=0*[1-9][0-9]*(?=[ \\t\\r\\n]|$)");

    private static boolean fieldReadsHaveEvidence(String report) {
        return report != null && FIELD_READ_EVIDENCE.matcher(report).find();
    }

    private static boolean presenceScanHasEvidence(String report) {
        return report != null && PRESENCE_SCAN_EVIDENCE.matcher(report).find();
    }

    // Only a complete, unambiguous static Intent getter probe may supply an extra key.
    // No session value is stored here or included in diagnostics.
    public static String sessionLinkExtra(Context ctx) {
        String report = readPresenceCandidates(ctx);
        if (report == null || !report.contains("session_link_v1 read_only=1 values=0 complete=1 dropped=0\n")) return null;
        java.util.regex.Matcher match = java.util.regex.Pattern.compile(
                "(?m)^session_link_selected=((?i:(?:[a-z][a-z0-9_]*\\.)*(?:extra[_.]?)?(?:session|chat|conversation)[_.]?id))$")
                .matcher(report);
        return match.find() && match.group(1).length() <= 80 ? match.group(1) : null;
    }

    private static boolean pushOriginHasEvidence(String report) {
        return report != null && java.util.regex.Pattern.compile(
                "(?m)^push_origin_(?:field|signature|invoke|caller|string) ").matcher(report).find();
    }

    private static boolean preservesPushOrigin(String existing, String next) {
        if (!pushOriginHasEvidence(existing)) return true;
        java.util.Set<String> lines = new java.util.HashSet<>(java.util.Arrays.asList(next.split("\\r?\\n")));
        for (String line : existing.split("\\r?\\n")) {
            // Version/matching controls can change; only actual origin evidence
            // must survive a refresh (including migration from the v196 scan).
            if (line.matches("push_origin_(field|signature|invoke|caller|string) .*")
                    && !lines.contains(line)) return false;
        }
        return true;
    }

    private static boolean pushUpstreamHasEvidence(String report) {
        return report != null && java.util.regex.Pattern.compile(
                "(?m)^push_upstream_(?:field|signature|invoke|caller|string) ").matcher(report).find();
    }

    private static boolean preservesPushUpstream(String existing, String next) {
        if (!pushUpstreamHasEvidence(existing)) return true;
        java.util.Set<String> lines = new java.util.HashSet<>(java.util.Arrays.asList(next.split("\\r?\\n")));
        for (String line : existing.split("\\r?\\n")) {
            if (line.startsWith("push_upstream_") && !line.startsWith("push_upstream_control ")
                    && !line.startsWith("push_upstream_v1 ") && !lines.contains(line)) return false;
        }
        return true;
    }

    private static boolean pushHandlerHasEvidence(String report) {
        return report != null && java.util.regex.Pattern.compile(
                "(?m)^push_handler_(?:field|signature|invoke|caller|string) ").matcher(report).find();
    }

    private static boolean preservesPushHandler(String existing, String next) {
        if (!pushHandlerHasEvidence(existing)) return true;
        java.util.Set<String> lines = new java.util.HashSet<>(java.util.Arrays.asList(next.split("\\r?\\n")));
        for (String line : existing.split("\\r?\\n")) {
            if (line.startsWith("push_handler_") && !line.startsWith("push_handler_control ")
                    && !line.startsWith("push_handler_v1 ") && !lines.contains(line)) return false;
        }
        return true;
    }

    private static boolean notificationSourceHasEvidence(String report) {
        return report != null && java.util.regex.Pattern.compile(
                "(?m)^notif_source_(?:field|signature|invoke|caller) ").matcher(report).find();
    }

    private static boolean preservesNotificationSource(String existing, String next) {
        if (!notificationSourceHasEvidence(existing)) return true;
        java.util.Set<String> lines = new java.util.HashSet<>(java.util.Arrays.asList(next.split("\\r?\\n")));
        for (String line : existing.split("\\r?\\n")) {
            if (line.startsWith("notif_source_") && !line.startsWith("notif_source_control ")
                    && !line.startsWith("notif_source_v1 ") && !lines.contains(line)) return false;
        }
        return true;
    }

    private static boolean notificationFlowHasEvidence(String report) {
        return report != null && java.util.regex.Pattern.compile(
                "(?m)^notif_flow_(?:field|signature|invoke|caller) ").matcher(report).find();
    }

    private static boolean preservesNotificationFlow(String existing, String next) {
        if (!notificationFlowHasEvidence(existing)) return true;
        java.util.Set<String> lines = new java.util.HashSet<>(java.util.Arrays.asList(next.split("\\r?\\n")));
        for (String line : existing.split("\\r?\\n")) {
            if (line.startsWith("notif_flow_") && !line.startsWith("notif_flow_control ")
                    && !line.startsWith("notif_flow_v1 ") && !lines.contains(line)) return false;
        }
        return true;
    }

    private static String capPresenceReport(String text, String marker) {
        if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                .length <= PRESENCE_CANDIDATE_MAX_BYTES) return text;
        int budget = PRESENCE_CANDIDATE_MAX_BYTES - marker.getBytes(
                java.nio.charset.StandardCharsets.UTF_8).length;
        int cut = Math.min(text.length(), budget);
        while (cut > 0 && text.substring(0, cut)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                .length > budget) {
            cut = (cut * 9) / 10;
        }
        int line = text.lastIndexOf('\n', cut);
        if (line > cut / 2) cut = line;
        // Avoid splitting a surrogate pair when a long line has no newline.
        if (cut > 0 && Character.isHighSurrogate(text.charAt(cut - 1))) cut--;
        return text.substring(0, cut)
                .replace("scan_complete=1", "scan_complete=0")
                .replaceFirst("complete=1", "complete=0") + marker;
    }

    public static void recordPresenceCandidates(String report) {
        if (report == null || report.isEmpty()) return;
        // A truncated report is by definition partial:
        // downgrade complete so it cannot block or
        // overwrite a genuinely complete one.
        final String text = capPresenceReport(report, "\n... truncated\n");
        try {
            WRITER.execute(() -> {
                try {
                    Context ctx = BlackBoxCore.getContext();
                    if (ctx == null) return;
                    try (RandomAccessFile f = new RandomAccessFile(
                            Registration.journal(ctx), "rw");
                         java.nio.channels.FileLock lock =
                                 writerLock(f)) {
                        if (lock == null) return;
                        String existing = readPresenceCandidates(ctx);
                        if (text.equals(existing)) return;
                        boolean attachReport = text.contains("\nattach_push_v1920 ");
                        boolean previousAttach = existing != null && existing.contains("\nattach_push_v1920 ");
                        if (previousAttach && !attachReport) return;
                        boolean attachUpgrade = attachReport && !previousAttach
                                && java.util.regex.Pattern.compile("(?m)^attach_push_reference ").matcher(text).find();
                        if (previousAttach && attachReport) {
                            java.util.Set<String> nextRows = new java.util.HashSet<>(java.util.Arrays.asList(text.split("\\r?\\n")));
                            for (String row : existing.split("\\r?\\n")) {
                                if (row.matches("attach_push_(reference|argument|signature|invoke|resolution|unresolved|field|method|field_access|control|schedule) .*")
                                        && !nextRows.contains(row)) return;
                            }
                            for (String lane : new String[]{"ak5", "a02", "6v0", "5v1", "a06", "73x", "attach"}) {
                                String full = "(?m)^attach_push_" + lane + "_v1920 scan_complete=1 ";
                                if (java.util.regex.Pattern.compile(full).matcher(existing).find()
                                        && !java.util.regex.Pattern.compile(full).matcher(text).find()) return;
                            }
                        }
                        String chainMode = "\npush_origin_scan_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0\n";
                        boolean chainReport = text.contains(chainMode);
                        boolean previousChain = existing != null && existing.contains(chainMode);
                        boolean referenceReport = text.contains("\npush_refs_v1920 ");
                        boolean previousReferences = existing != null && existing.contains("\npush_refs_v1920 ");
                        if (previousReferences && !referenceReport) return;
                        boolean referenceUpgrade = referenceReport && !previousReferences
                                && java.util.regex.Pattern.compile("(?m)^push_refs_(singleton|upstream)_reference ").matcher(text).find();
                        if (previousReferences && referenceReport) {
                            java.util.Set<String> nextRows = new java.util.HashSet<>(java.util.Arrays.asList(text.split("\\r?\\n")));
                            for (String row : existing.split("\\r?\\n")) {
                                if (row.matches("push_refs_(singleton|upstream)_(reference|signature|invoke|resolution|unresolved) .*")
                                        && !nextRows.contains(row)) return;
                            }
                            for (String lane : new String[]{"singleton", "upstream"}) {
                                String full = "(?m)^push_refs_" + lane + "_v1920 scan_complete=1 ";
                                if (java.util.regex.Pattern.compile(full).matcher(existing).find()
                                        && !java.util.regex.Pattern.compile(full).matcher(text).find()) return;
                            }
                        }
                        // New targets must replace older-version caches even when the old
                        // origin pass used all its budget. Within this version preserve rows.
                        if (previousChain && !chainReport) return;
                        boolean chainUpgrade = attachUpgrade || referenceUpgrade || chainReport && !previousChain && java.util.regex.Pattern.compile(
                                "(?m)^push_chain_(field|signature|invoke) ").matcher(text).find();
                        if (!chainUpgrade && !preservesPushOrigin(existing, text)) return;
                        if (previousChain && chainReport) {
                            java.util.Set<String> nextRows = new java.util.HashSet<>(java.util.Arrays.asList(text.split("\\r?\\n")));
                            for (String row : existing.split("\\r?\\n")) {
                                if (row.matches("(push_chain_(field|signature|invoke)|push_origin_entry_caller) .*")
                                        && !nextRows.contains(row)) return;
                            }
                            String completePattern = "(?m)^method_dump push_chain_v1920 .* scan_complete=1 ";
                            if (java.util.regex.Pattern.compile(completePattern).matcher(existing).find()
                                    && !java.util.regex.Pattern.compile(completePattern).matcher(text).find()) return;
                            // Caller coverage can be complete while the separate one-hop
                            // dump is capped. Preserve that independent completeness too.
                            String callersComplete = "(?m)^push_origin_callers_v1920 .* scan_complete=1 ";
                            if (java.util.regex.Pattern.compile(callersComplete).matcher(existing).find()
                                    && !java.util.regex.Pattern.compile(callersComplete).matcher(text).find()) return;
                        }
                        // 1.9.6 retires every other scan. Their rows/counts must not
                        // prevent an origin-only refresh, even for the same origin rows.
                        // The origin evidence guard above still rejects any lost row.
                        String originMode = "\npush_origin_scan_v1920 read_only=1 values=0 content=0 guest_invocation=0 legacy_probes=0\n";
                        boolean originOnlyReport = text.contains(originMode);
                        if (existing != null && existing.contains(originMode)) {
                            if (!originOnlyReport) return;
                            if (existing.contains("scan_complete=1") && !text.contains("scan_complete=1")) return;
                        }
                        boolean pushOriginUpgrade = originOnlyReport || (pushOriginHasEvidence(text)
                                && !pushOriginHasEvidence(existing));
                        if (!pushOriginUpgrade && !preservesPushUpstream(existing, text)) return;
                        // Positive upstream evidence upgrades 1.9.2 even when its
                        // first pass exhausts the deadline or older report budgets.
                        boolean pushUpstreamUpgrade = pushUpstreamHasEvidence(text)
                                && !pushUpstreamHasEvidence(existing);
                        if (!pushOriginUpgrade && !pushUpstreamUpgrade && !preservesPushHandler(existing, text)) return;
                        // Positive handler evidence upgrades 1.9.1 even when its
                        // first pass leaves older probes incomplete or omitted.
                        boolean pushHandlerUpgrade = pushHandlerHasEvidence(text)
                                && !pushHandlerHasEvidence(existing);
                        if (!pushOriginUpgrade && !pushUpstreamUpgrade && !pushHandlerUpgrade && !preservesNotificationSource(existing, text)) return;
                        // Positive source evidence upgrades 1.9.0 even if the
                        // first pass consumed the deadline before older probes.
                        boolean notificationSourceUpgrade = notificationSourceHasEvidence(text)
                                && !notificationSourceHasEvidence(existing);
                        if (!pushOriginUpgrade && !pushUpstreamUpgrade && !pushHandlerUpgrade && !notificationSourceUpgrade && !preservesNotificationFlow(existing, text)) return;
                        // A budgeted (1.5.0+) report replaces
                        // an older unbudgeted one even when
                        // its scan was partial: the old
                        // report is what overflowed export.
                        // 1.5.1: keep the report with the
                        // most candidates. A truncated scan
                        // (6 candidates on device) must not
                        // overwrite a fuller one (24), and
                        // the display cap already keeps an
                        // old oversized report from breaking
                        // export. Equal counts: a complete
                        // report beats a partial one.
                        // 1.6.1: evidence outranks every marker/count upgrade.
                        // Empty stored reports may always be refreshed, including
                        // by another empty scan with newer failure categories.
                        // 1.6.2: source metadata may refresh empty storage, but
                        // header/entry counts alone never constitute DEX evidence.
                        if (!pushOriginUpgrade && !pushUpstreamUpgrade && !pushHandlerUpgrade && !notificationSourceUpgrade && existing != null && presenceScanHasEvidence(existing)) {
                            if (!presenceScanHasEvidence(text)) return;
                            // 1.7.0: unrelated method evidence must not erase
                            // field readers after an empty/failed/deadline scan.
                            if (fieldReadsHaveEvidence(existing) && !fieldReadsHaveEvidence(text)) return;
                            if (fieldReadsHaveEvidence(existing) && existing.contains("field_reads_6yp_v2")
                                    && !text.contains("field_reads_6yp_v2")) return;
                            int existingCount =
                                    presenceCandidateCount(existing);
                            int newCount =
                                    presenceCandidateCount(text);
                            // A stored report truncated at
                            // the 30k guard lost tail names;
                            // a complete new report replaces
                            // it even with fewer candidates.
                            boolean existingTruncated =
                                    existing.contains("... truncated");
                            // 1.5.7: replace the unfiltered 1.5.6
                            // package list with connection clues
                            // and the expanded class descriptions,
                            // even with fewer candidates or a
                            // deadline-truncated string/xref scan.
                            boolean gatewayUpgrade =
                                    text.contains("filtered=connection+HatchGateway")
                                    && !existing.contains("filtered=connection+HatchGateway");
                            // 1.5.8: exact gateway method bodies and expanded
                            // descriptions upgrade even a fuller 1.5.7 scan.
                            boolean methodDumpUpgrade =
                                    text.contains("method_dump gateway_entry_v1")
                                    && !existing.contains("method_dump gateway_entry_v1");
                            // 1.5.9: reverse constructor callers supersede 1.5.8,
                            // including when the new scan hits its deadline.
                            boolean callerXrefUpgrade =
                                    text.contains("caller_xref lifecycle_constructors_v1")
                                    && !existing.contains("caller_xref lifecycle_constructors_v1");
                            // 1.6.0: exact A0A callers + lifecycle-state evidence
                            // replace 1.5.9 even with fewer candidates/partial scans.
                            boolean engineCallerUpgrade =
                                    text.contains("caller_xref engine_a0a_v1")
                                    && !existing.contains("caller_xref engine_a0a_v1");
                            // 1.6.4: exact eight-boolean state constructor callers
                            // supersede 1.6.3 even with fewer candidates/partial scans.
                            boolean stateCallerUpgrade =
                                    text.contains("caller_xref state_6yp_constructor_v1")
                                    && !existing.contains("caller_xref state_6yp_constructor_v1");
                            // 1.6.5: dispatch/state-factory/entry-chain method bodies
                            // upgrade 1.6.4 after the shared positive-evidence guard.
                            boolean lifecycleDumpUpgrade =
                                    text.contains("method_dump lifecycle_dispatch_v1")
                                    && !existing.contains("method_dump lifecycle_dispatch_v1");
                            // 1.7.3: entry dumps/callers upgrade the prior probe only
                            // after the existing evidence and field-reader guards.
                            boolean presenceEntryUpgrade =
                                    text.contains("method_dump presence_entry_v1")
                                    && !existing.contains("method_dump presence_entry_v1");
                            // 1.7.4: lease entry metadata/dumps/xrefs upgrade only
                            // after the same positive-evidence and reader guards.
                            boolean leaseEntryUpgrade =
                                    text.contains("method_dump lease_entry_v1")
                                    && !existing.contains("method_dump lease_entry_v1");
                            boolean notificationFlowUpgrade = notificationFlowHasEvidence(text) && !notificationFlowHasEvidence(existing);
                            boolean sessionLinkUpgrade = text.contains("session_link_v1") && !existing.contains("session_link_v1");
                            // 1.7.1: compact, filtered readers replace the v1 report;
                            // positive readers also replace an earlier zero-hit probe.
                            boolean fieldReadsUpgrade =
                                    (text.contains("field_reads_6yp_v2")
                                        && !existing.contains("field_reads_6yp_v2"))
                                    || (fieldReadsHaveEvidence(text) && !fieldReadsHaveEvidence(existing));
                            // A report carrying method-scan
                            // results replaces one without,
                            // whatever the class counts: the
                            // old count was duplicate-inflated
                            // and method hits must not be
                            // discarded with it.
                            boolean methodUpgrade =
                                    (text.contains("method_scan")
                                        && !existing.contains("method_scan"))
                                    || (text.contains("string_scan")
                                        && !existing.contains("string_scan"))
                                    || (text.contains("xref_scan")
                                        && !existing.contains("xref_scan"))
                                    || (text.contains("class_describe")
                                        && !existing.contains("class_describe"))
                                    || (text.contains("package_scan")
                                        && !existing.contains("package_scan"))
                                    || gatewayUpgrade
                                    || methodDumpUpgrade
                                    || callerXrefUpgrade
                                    || engineCallerUpgrade
                                    || stateCallerUpgrade
                                    || lifecycleDumpUpgrade
                                    || presenceEntryUpgrade
                                    || leaseEntryUpgrade
                                    || sessionLinkUpgrade
                                    || notificationFlowUpgrade
                                    || fieldReadsUpgrade;
                            // A complete string scan is not
                            // replaced by a deadline-truncated
                            // one; a complete new scan replaces
                            // a truncated stored one.
                            boolean existingStringComplete =
                                    stringScanComplete(existing);
                            boolean newStringComplete =
                                    stringScanComplete(text);
                            if (existingStringComplete
                                    && !newStringComplete
                                    && !gatewayUpgrade
                                    && !methodDumpUpgrade
                                    && !callerXrefUpgrade
                                    && !engineCallerUpgrade
                                    && !stateCallerUpgrade
                                    && !lifecycleDumpUpgrade
                                    && !presenceEntryUpgrade
                                    && !leaseEntryUpgrade
                                    && !sessionLinkUpgrade
                                    && !notificationFlowUpgrade
                                    && !fieldReadsUpgrade
                                    && existing.contains("xref_scan")
                                    && text.contains("string_scan")
                                    && (!text.contains("class_describe")
                                        || existing.contains(
                                            "class_describe"))
                                    && (!text.contains("package_scan")
                                        || existing.contains(
                                            "package_scan")))
                                return;
                            if (newStringComplete
                                    && !existingStringComplete
                                    && existing.contains("string_scan"))
                                methodUpgrade = true;
                            if (existingCount > newCount
                                    && !methodUpgrade
                                    && !(existingTruncated
                                        && text.contains("complete=1")))
                                return;
                            // Equal counts lose no names;
                            // a new report carrying coverage
                            // stats replaces one without.
                            boolean statsUpgrade =
                                    text.contains("dex=")
                                    && !existing.contains("dex=");
                            if (existingCount == newCount
                                    && existing.contains("complete=1")
                                    && !text.contains("complete=1")
                                    && !statsUpgrade
                                    && !methodUpgrade)
                                return;
                        }
                        AtomicFile store = new AtomicFile(
                                presenceCandidatesFile(ctx));
                        FileOutputStream stream = store.startWrite();
                        try {
                            stream.write(text.getBytes(
                                    java.nio.charset.StandardCharsets.UTF_8));
                            stream.flush();
                            store.finishWrite(stream);
                        } catch (Exception failure) {
                            store.failWrite(stream);
                        }
                    }
                } catch (Exception | LinkageError ignored) { }
            });
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // candidates=N from the report header; -1 when
    // absent (pre-1.4.9 or malformed), so any counted
    // report replaces it.
    private static int presenceCandidateCount(String report) {
        if (report == null) return -1;
        int at = report.indexOf("candidates=");
        if (at < 0) return -1;
        int i = at + "candidates=".length();
        int value = 0;
        boolean any = false;
        while (i < report.length()
                && Character.isDigit(report.charAt(i))) {
            value = value * 10 + (report.charAt(i) - '0');
            any = true;
            i++;
        }
        return any ? value : -1;
    }
    // string_scan header present with deadline_hit=0.
    private static boolean stringScanComplete(String report) {
        return scanComplete(report, "string_scan")
                && scanComplete(report, "xref_scan");
    }
    private static boolean scanComplete(String report,
            String marker) {
        if (report == null) return false;
        int at = report.indexOf(marker);
        if (at < 0) return true;
        if (at < 0) return false;
        int end = report.indexOf('\n', at);
        String line = end < 0 ? report.substring(at)
                : report.substring(at, end);
        return line.contains("deadline_hit=0");
    }
    // Bounded read; null when absent/unreadable. Caller
    // either holds the journal lock or accepts a racy
    // display read (AtomicFile keeps writes whole).
    private static String readPresenceCandidates(Context ctx) {
        try {
            File file = presenceCandidatesFile(ctx);
            if (!file.isFile()) return null;
            byte[] buf = new byte[PRESENCE_CANDIDATE_MAX_BYTES + 1024];
            int total = 0;
            // AtomicFile.openRead recovers the backup if a
            // write was interrupted mid-replace.
            try (FileInputStream in =
                    new AtomicFile(file).openRead()) {
                int r;
                while (total < buf.length
                        && (r = in.read(buf, total,
                                buf.length - total)) > 0)
                    total += r;
            }
            if (total == 0) return null;
            return new String(buf, 0, total,
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception | LinkageError e) {
            return null;
        }
    }
    private static String presenceCandidatesForSummary(Context ctx) {
        String text = readPresenceCandidates(ctx);
        if (text == null) return "(none recorded yet)";
        text = text.trim();
        // Guard old/oversized files without silently losing the tail.
        return capPresenceReport(text,
                "\n... candidate report truncated for export"
                + "; stored chars=" + text.length());
    }
    // Global svc checkin bind+start minus phenotype, for the
    // trigger's post-send activity check. Global, not
    // per-profile: a delta proves checkin activity happened
    // somewhere, not that this profile's checkin completed.
    public static int svcCheckinActivityCount() {
        try {
            Context ctx = BlackBoxCore.getContext();
            if (ctx == null) return -1;
            int[] cc = readCheckinCounters(ctx);
            synchronized (ccPending) {
                for (int i = 0; i < CC_COUNT; i++)
                    cc[i] = (int) Math.min(Integer.MAX_VALUE,
                            (long) cc[i] + ccPending[i]);
            }
            return cc[CC_SVC_CHECKIN_BIND]
                    + cc[CC_SVC_CHECKIN_START]
                    - cc[CC_SVC_CHECKIN_PHENOTYPE];
        } catch (RuntimeException | LinkageError e) {
            return -1;
        }
    }
    public static void probeTriggerWait(int state) {
        bumpCumulative(state == 0 ? CC_TRIGGER_WAITING
                : state == 1 ? CC_TRIGGER_PROCESS_UP
                : CC_TRIGGER_WAIT_TIMEOUT);
    }
    public static void probeBroadcastLoopGuard() {
        bumpCumulative(CC_BC_LOOP_GUARD);
    }
    public static void probeCheckinTriggerThread(boolean start) {
        probeCategory(start ? Client.reg_checkin_trigger_thread_start
                : Client.reg_checkin_trigger_thread_done);
    }
    public static void probeMainHeartbeat(boolean slow) {
        probeCategory(slow ? Client.reg_checkin_heartbeat_slow
                : Client.reg_checkin_heartbeat_ok);
    }

    // Checkin/MCS/GSF service bind/start categories. Class/action are
    // matched against known substrings only; neither is recorded.
    public static void probeGmsService(String pkg, String cls, String action,
                                       boolean start, boolean blocked) {
        // 1.3.79: svc probes run in the caller process (bind/start
        // hooks), which is often Muse, not the GMS provider. The
        // old provider gate dropped every non-blocked caller-side
        // probe, so zero checkin/MCS counts were a routing leak,
        // not evidence GMS never triggers them. Classification
        // below only records checkin/MCS/GSF matches (and blocked
        // binds), so recording from any identified guest process
        // cannot flood the ring with unrelated binds.
        if (providerProcess == 0 && clientProcess == 0 && otherProcess == 0) return;
        try {
            String c = cls == null ? "" : cls.toLowerCase(java.util.Locale.US);
            String a = action == null ? "" : action.toLowerCase(java.util.Locale.US);
            boolean gsf = "com.google.android.gsf".equals(pkg);
            boolean checkin = c.contains("checkin") || a.contains("checkin");
            boolean mcs = c.contains(".mcs.") || c.contains("mcsservice")
                    || c.contains(".gcm.") || c.contains("gcmservice")
                    || c.contains("cloudmessaging")
                    || c.contains("gtalk") || a.contains("gtalk");
            if (blocked) {
                client(Client.gms_svc_blocked_bind);
                client(blockedRule(pkg, c));
                Client combo = gsf ? Client.gms_svc_blocked_gsf
                        : checkin ? Client.gms_svc_blocked_checkin
                        : mcs ? Client.gms_svc_blocked_mcs
                        : (pkg == null && cls == null && action == null)
                                ? Client.gms_svc_blocked_unknown
                                : Client.gms_svc_blocked_other;
                client(combo);
                client(providerProcess != 0 ? Client.gms_svc_caller_gms
                        : clientProcess != 0 ? Client.gms_svc_caller_muse
                        : Client.gms_svc_caller_other);
                if (combo == Client.gms_svc_blocked_other
                        || combo == Client.gms_svc_blocked_unknown) {
                    client("com.google.android.gms".equals(pkg) ? Client.gms_svc_pkg_gms
                            : gsf ? Client.gms_svc_pkg_gsf
                            : "com.facebook.aura".equals(pkg) ? Client.gms_svc_pkg_muse
                            : Client.gms_svc_pkg_other);
                    client(a.isEmpty() ? Client.gms_svc_action_unknown
                            : knownRegistrationAction(action)
                                    ? Client.gms_svc_action_register
                            : a.contains("checkin") ? Client.gms_svc_action_checkin
                            : (a.contains("gtalk") || a.contains("mcs")
                                    || a.contains("gcm"))
                                    ? Client.gms_svc_action_mcs
                            : Client.gms_svc_action_other);
                }
                return;
            }
            if (gsf) {
                client(start ? Client.gms_svc_gsf_start : Client.gms_svc_gsf_bind);
            } else if (checkin) {
                // 1.4.1: PhenotypeCheckinService also contains
                // "checkin"; count it apart so svc checkin
                // start growth is not read as device checkin.
                if (c.contains("phenotype"))
                    bumpCumulative(CC_SVC_CHECKIN_PHENOTYPE);
                bumpCumulative(start ? CC_SVC_CHECKIN_START
                        : CC_SVC_CHECKIN_BIND);
                client(start ? Client.gms_svc_checkin_start : Client.gms_svc_checkin_bind);
                client(start ? Client.reg_identity_checkin_start
                        : Client.reg_identity_checkin_bind);
            } else if (mcs) {
                client(start ? Client.gms_svc_mcs_start : Client.gms_svc_mcs_bind);
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.81: mirror of GmsCore.isBlockedGmsBloatService
    // substrings, classified for diagnostics only.
    private static Client blockedRule(String pkg, String c) {
        if ("com.android.vending".equals(pkg)) return Client.gms_svc_rule_vending;
        if (c.contains(".wearable.")) return Client.gms_svc_rule_wearable;
        if (c.contains(".nearby.")) return Client.gms_svc_rule_nearby;
        if (c.contains(".tapandpay.") || c.contains(".wallet."))
            return Client.gms_svc_rule_pay;
        if (c.contains(".cast.") || c.contains(".car."))
            return Client.gms_svc_rule_cast_car;
        if (c.contains(".fitness.")) return Client.gms_svc_rule_fitness;
        if (c.contains(".mdm.")) return Client.gms_svc_rule_mdm;
        if (c.contains(".thunderbird.") || c.contains(".usagereporting.")
                || c.contains(".clearcut.") || c.contains(".tron.")
                || c.contains(".herrevad."))
            return Client.gms_svc_rule_telemetry;
        if (c.contains(".contextmanager.") || c.contains(".location.reporting."))
            return Client.gms_svc_rule_context_location;
        if (c.contains(".kids.")) return Client.gms_svc_rule_kids;
        if (c.contains(".devicedoctor.") || c.contains(".feedback."))
            return Client.gms_svc_rule_doctor_feedback;
        return Client.gms_svc_rule_other;
    }
    // 1.3.80: GSF/GMS content-provider access outcome. Authority
    // is classified only; the returned data is never read here.
    // outcome: 0 ok, 1 null, 2 denied, 3 guest-routed.
    public static void probeGsfProvider(String authority, int outcome) {
        if (providerProcess == 0 && clientProcess == 0 && otherProcess == 0) return;
        try {
            String a = authority == null ? "" : authority.toLowerCase(java.util.Locale.US);
            boolean gsf = a.contains("com.google.android.gsf") || a.contains("gservices");
            boolean gms = a.contains("com.google.android.gms");
            if (!gsf && !gms) return;
            if (gsf) {
                client(outcome == 0 ? Client.gms_gsf_provider_ok
                        : outcome == 2 ? Client.gms_gsf_provider_denied
                        : outcome == 3 ? Client.gms_gsf_provider_guest
                        : Client.gms_gsf_provider_null);
            } else {
                client(outcome == 0 ? Client.gms_gms_provider_ok
                        : outcome == 2 ? Client.gms_gms_provider_denied
                        : Client.gms_gms_provider_null);
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.80: checkin/MCS broadcast send categories. Action is
    // classified only, never recorded.
    public static void probeCheckinBroadcast(String action) {
        if (providerProcess == 0 && clientProcess == 0 && otherProcess == 0) return;
        try {
            String a = action == null ? "" : action.toLowerCase(java.util.Locale.US);
            if (a.contains("checkin")) {
                client(Client.gms_bc_checkin_send);
                client(Client.reg_identity_checkin_broadcast);
            }
            else if (a.contains("gtalk")) client(Client.gms_bc_gtalk_send);
            else if (a.contains("mcs") || a.contains("gcm")) client(Client.gms_bc_mcs_send);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.8.3: observe an existing GMS broadcast only. No extra dispatch/query.
    // These are reported state events, never proof of an authenticated/live MCS session.
    public static void probeMcsConnection(android.content.Intent intent) {
        if (providerProcess == 0 || intent == null) return;
        bumpCumulative(CC_MCS_CONTROL);
        String action = intent.getAction();
        if (!("com.google.android.gcm.intent.SERVICE_STATE".equals(action)
                || "com.google.android.gcm.intent.CONNECTION".equals(action)
                || "com.google.android.gsf.action.CONNECTION_STATE_CHANGED".equals(action))) return;
        bumpCumulative(CC_MCS_STATE_OBSERVED);
        int category = CC_MCS_UNKNOWN;
        try {
            android.os.Bundle extras = intent.getExtras();
            Object state = extras == null ? null : extras.get("connected");
            if (state == null && extras != null) state = extras.get("connection_state");
            if (Boolean.TRUE.equals(state) || "connected".equals(state)) category = CC_MCS_CONNECTED;
            else if (Boolean.FALSE.equals(state) || "disconnected".equals(state)) category = CC_MCS_DISCONNECTED;
            else if ("connecting".equals(state)) category = CC_MCS_CONNECTING;
        } catch (RuntimeException | LinkageError ignored) { }
        bumpCumulative(category);
    }

    public static String checkinProbeCounters(Context ctx) {
        int[] cc = readCheckinCounters(ctx);
        synchronized (ccPending) {
            for (int i = 0; i < CC_COUNT; i++) cc[i] = (int) Math.min(Integer.MAX_VALUE, (long) cc[i] + ccPending[i]);
        }
        return "checkin_probe_v2 counters=cumulative values=0\n"
                + "checkin_control gservices_query=" + cc[CC_GSF_QUERY] + " guest_route=" + cc[CC_GSF_ROUTE_GUEST]
                + " same_route=" + cc[CC_GSF_ROUTE_SAME] + " results_null_nonnull_error="
                + cc[CC_GSF_RESULT_NULL] + "/" + cc[CC_GSF_RESULT_NONNULL] + "/" + cc[CC_GSF_RESULT_ERROR] + "\n"
                + "mcs_connection broadcast_control=" + cc[CC_MCS_CONTROL] + " state_observed=" + cc[CC_MCS_STATE_OBSERVED]
                + " connected_disconnected_connecting_unknown=" + cc[CC_MCS_CONNECTED] + "/" + cc[CC_MCS_DISCONNECTED]
                + "/" + cc[CC_MCS_CONNECTING] + "/" + cc[CC_MCS_UNKNOWN]
                + " current_state=unknown evidence=reported_event zero_is_not_disconnected\n";
    }

    // 1.3.81: registration bind intent field categories.
    // keys is the extras key set only; extraPkg/callerPkg are
    // classified, never recorded. No sender value is read.
    public static void probeRegistrationRequest(java.util.Set<String> keys,
            String extraPkg, String intentPkg, String callerPkg, String hostPkg) {
        if (providerProcess == 0 && clientProcess == 0 && otherProcess == 0) return;
        client(Client.reg_req_probe_hit);
        try {
            boolean some = keys != null && !keys.isEmpty();
            client(some ? Client.reg_req_extras_some : Client.reg_req_extras_none);
            client(some && keys.contains("sender")
                    ? Client.reg_req_sender_present : Client.reg_req_sender_absent);
            client(some && keys.contains("app")
                    ? Client.reg_req_app_present : Client.reg_req_app_absent);
            client(some && (keys.contains("subtype") || keys.contains("X-subtype"))
                    ? Client.reg_req_subtype_present : Client.reg_req_subtype_absent);
            client(pkgCategory(extraPkg, hostPkg, 0));
            client(pkgCategory(intentPkg, hostPkg, 1));
            client(pkgCategory(callerPkg, hostPkg, 2));
        } catch (RuntimeException | LinkageError ignored) {
            client(Client.reg_req_probe_miss);
        }
    }
    private static Client pkgCategory(String pkg, String hostPkg, int which) {
        int kind = pkg == null || pkg.isEmpty() ? 4
                : "com.facebook.aura".equals(pkg) ? 0
                : "com.google.android.gms".equals(pkg) ? 1
                : pkg.equals(hostPkg) ? 2 : 3;
        return Client.values()[Client.reg_req_extrapkg_muse.ordinal() + which * 5 + kind];
    }
    // 1.3.83: DNS lookup category from the guest GMS process.
    // Hostname classified only; distinguishes GMS trying to reach
    // IID/FCM/MCS endpoints from local rejection before network.
    // outcome: 0 = non-empty answer, 1 = empty/null answer,
    // 2 = exception. ok/fail kept for .83 comparability, but ok
    // now means a non-empty final answer, not merely a non-null
    // hook return.
    public static void probeDns(String hostname, int outcome) {
        if (clientProcess > 0) MuseEvidence.dns(outcome);
        if (providerProcess == 0) return;
        try {
            String h = hostname == null ? "" : hostname.toLowerCase(java.util.Locale.US);
            // 1.4.3: cumulative DNS categories (ring evicts).
            // Resolution attempt only; proves neither connect
            // nor checkin completion. Google hosts include
            // unrelated traffic.
            if (h.contains("google") || h.contains("gstatic")
                    || h.contains("android.com"))
                bumpCumulative(outcome == 0
                        ? CC_DNS_GOOGLE_OK : CC_DNS_GOOGLE_ERR);
            if (h.contains("checkin"))
                bumpCumulative(CC_DNS_CHECKIN_HOST);
            if (h.contains("gstatic") || h.contains("connectivitycheck")
                    || h.contains("clients3.google") || h.contains("android.com"))
                client(Client.gms_net_dns_control);
            client(h.contains("iid") || h.contains("instanceid") ? Client.gms_net_dns_iid
                    : h.contains("fcm") || h.contains("firebase") ? Client.gms_net_dns_fcm
                    : h.contains("mtalk") || h.contains("mcs") || h.contains("gtalk")
                            ? Client.gms_net_dns_mcs
                    : h.contains("google") ? Client.gms_net_dns_google
                    : Client.gms_net_dns_other);
            client(outcome == 0 ? Client.gms_net_dns_final_ok
                    : outcome == 2 ? Client.gms_net_dns_final_error
                    : Client.gms_net_dns_final_empty);
            client(outcome == 0 ? Client.gms_net_dns_ok : Client.gms_net_dns_fail);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.84: identity-view consistency probes. Categories only;
    // concrete UIDs and package names are never recorded.
    private static volatile int lastCreatorUid = -2, lastPackageUid = -2;
    private static int uidKind(int uid, int hostUid) {
        return uid < 0 ? 3 : uid == hostUid ? 1 : uid >= 10000 ? 0 : 2;
    }
    private static void identityMatch() {
        int creator = lastCreatorUid, pkg = lastPackageUid;
        client(creator < 0 || pkg < 0 ? Client.reg_id_match_unknown
                : creator == pkg ? Client.reg_id_match_yes
                : Client.reg_id_match_no);
    }
    public static void probeIdentityCreatorPkg(String pkg, String hostPkg) {
        if (providerProcess == 0) return;
        try {
            int kind = pkg == null || pkg.isEmpty() ? 4
                    : "com.facebook.aura".equals(pkg) ? 0
                    : "com.google.android.gms".equals(pkg) ? 1
                    : pkg.equals(hostPkg) ? 2 : 3;
            client(Client.values()[Client.reg_id_creator_pkg_muse.ordinal() + kind]);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    public static void probeIdentityCreatorUid(int uid, int hostUid) {
        if (providerProcess == 0) return;
        try {
            lastCreatorUid = uid;
            client(Client.values()[Client.reg_id_creator_uid_guest.ordinal()
                    + uidKind(uid, hostUid)]);
            identityMatch();
        } catch (RuntimeException | LinkageError ignored) { }
    }
    public static void probeIdentityPackageUid(String argPkg, Integer uid,
            boolean error, int hostUid) {
        if (providerProcess == 0) return;
        if (!"com.facebook.aura".equals(argPkg)
                && !"com.google.android.gms".equals(argPkg)) return;
        try {
            if (error || uid == null) {
                client(Client.reg_id_pkguid_error);
                return;
            }
            lastPackageUid = uid;
            client(Client.values()[Client.reg_id_pkguid_guest.ordinal()
                    + uidKind(uid, hostUid)]);
            identityMatch();
        } catch (RuntimeException | LinkageError ignored) { }
    }
    public static void probeIdentityPackageUidFix(boolean applied) {
        if (providerProcess == 0) return;
        try {
            client(applied ? Client.reg_id_pkguid_fix_applied
                    : Client.reg_id_pkguid_fix_fallback);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    public static void probeIdentityPackagesForUid(String[] pkgs, String hostPkg) {
        if (providerProcess == 0) return;
        try {
            int kind = 4;
            if (pkgs != null) {
                for (String pkg : pkgs) {
                    if ("com.facebook.aura".equals(pkg)) { kind = 0; break; }
                    if ("com.google.android.gms".equals(pkg)) kind = 1;
                    else if (pkg != null && pkg.equals(hostPkg) && kind > 2) kind = 2;
                    else if (pkg != null && kind > 3) kind = 3;
                }
            }
            client(Client.values()[Client.reg_id_pkgsforuid_muse.ordinal() + kind]);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    public static void probeIdentityBinder(int myUid, int callingBUid, int hostUid) {
        if (providerProcess == 0 && clientProcess == 0 && otherProcess == 0) return;
        try {
            int binder = myUid == hostUid ? 0 : myUid >= 10000 ? 1 : 2;
            client(Client.values()[Client.reg_id_binder_host.ordinal() + binder]);
            int calling = callingBUid == hostUid ? 1 : callingBUid >= 10000 ? 0 : 2;
            client(Client.values()[Client.reg_id_calling_buid_guest.ordinal() + calling]);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    public static void probeOnBindError(Throwable e) {
        if (providerProcess == 0) return;
        try {
            client(e instanceof SecurityException ? Client.reg_onbind_error_security
                    : e instanceof RuntimeException ? Client.reg_onbind_error_runtime
                    : Client.reg_onbind_error_other);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.83: descriptor category of the registration service
    // binder handed to Muse (Messenger vs other). No wrapper.
    public static void probeMessengerDescriptor(String descriptor) {
        if (providerProcess == 0 && clientProcess == 0 && otherProcess == 0) return;
        try {
            client(descriptor == null || descriptor.isEmpty()
                    ? Client.reg_msg_descriptor_absent
                    : descriptor.contains("IMessenger")
                            ? Client.reg_msg_descriptor_messenger
                            : Client.reg_msg_descriptor_other);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.88: FCM availability branch as seen at the container
    // package-manager layer when guest Muse queries the GMS
    // package (the GoogleApiAvailability path). outcome:
    // 0 ok, 1 missing, 2 disabled, 3 error.
    public static void probeFcmAvailability(String pkg, int outcome) {
        if (clientProcess == 0 && providerProcess == 0 && otherProcess == 0) return;
        if (!"com.google.android.gms".equals(pkg)) return;
        try {
            client(Client.values()[Client.reg_fcm_avail_ok.ordinal()
                    + Math.max(0, Math.min(3, outcome))]);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.89: vending presentation outcome. kind: 0 package
    // info from host, 1 fake fallback, 2 absent, 3 signature
    // present, 4 signature absent, 5 app info from host,
    // 6 app info absent, 7 checkSignatures match,
    // 8 mismatch, 9 unknown.
    // 1.3.90: GSF provider route category (0 guest, 1 host
    // fallback, 2 null). Enum only.
    // 1.3.91: kind 3 = provider in same process, host fallback.
    // .90 diag showed no reg_gsf_route at all: guest GMS may
    // query GServices before identify() runs, and the old
    // guard dropped those. Unidentified callers now write the
    // REG ring directly as P999 so route-not-triggered and
    // probe-dropped are distinguishable.
    public static void probeGsfRoute(int kind) {
        // 1.4.4: cumulative copy as positive control: if
        // route counts grow while gservices op stays zero,
        // the provider is reached but not through
        // ContentProviderStub query/write/call (same-process
        // and host-fallback routes bypass that stub).
        bumpCumulative(kind == 0 ? CC_GSF_ROUTE_GUEST
                : kind == 1 ? CC_GSF_ROUTE_HOST
                : kind == 3 ? CC_GSF_ROUTE_SAME
                : CC_GSF_ROUTE_NULL);
        try {
            Client event = Client.values()[Client.reg_gsf_route_guest.ordinal()
                    + Math.max(0, Math.min(3, kind))];
            if (clientProcess == 0 && providerProcess == 0 && otherProcess == 0) {
                writeReg(event, 999);
            } else {
                client(event);
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.91: one-time guest GMS/GSF identity reset outcome
    // (0 done, 1 fail, 2 skip) per profile, written from the
    // main process as P(900+userId). Enum only.
    public static void probeGmsReset(int kind, int userId) {
        try {
            Client event = Client.values()[Client.reg_gms_reset_done.ordinal()
                    + Math.max(0, Math.min(2, kind))];
            writeReg(event, 900 + Math.max(0, Math.min(90, userId)));
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // Direct REG-ring write for callers client() would drop
    // (unidentified guest process, host main process). Same
    // file/format as client(); 5s in-process dedup per event.
    private static void writeReg(Client event, int number) {
        try {
            long time = System.currentTimeMillis();
            int code = event.ordinal();
            synchronized (lastClient) {
                long elapsed = time - lastClient[code];
                if (elapsed >= 0 && elapsed < 5000) return;
                lastClient[code] = time;
            }
            WRITER.execute(() -> {
                try (RandomAccessFile data = new RandomAccessFile(
                        clientFile(BlackBoxCore.getContext(), Ring.REG), "rw");
                     java.nio.channels.FileLock lock = writerLock(data)) {
                    if (lock == null) return;
                    int at = data.length() >= 4 ? data.readInt() : 0;
                    if (at < 0 || at >= Ring.REG.cap) at = 0;
                    data.seek(4L + 16L * at);
                    data.writeLong(time);
                    data.writeInt(number);
                    data.writeInt(code);
                    data.seek(0);
                    data.writeInt((at + 1) % Ring.REG.cap);
                } catch (Exception | LinkageError ignored) { }
            });
        } catch (RuntimeException | LinkageError ignored) { }
    }
    public static void probeVendingPresentation(int kind) {
        if (clientProcess == 0 && providerProcess == 0 && otherProcess == 0) return;
        try {
            client(Client.values()[Client.reg_vending_pkg_host.ordinal()
                    + Math.max(0, Math.min(9, kind))]);
        } catch (RuntimeException | LinkageError ignored) { }
    }
    // 1.3.88: identity read path categories. uri/method/arg are
    // classified only; values are never read or recorded. A
    // settings provider call means the in-process name-value
    // cache missed; a cache hit never reaches the provider, so
    // hit state stays unknown. Pairing of identity and security
    // token cannot be compared without values/hashes, so it is
    // reported unknown once both paths were seen in-process.
    private static volatile boolean sawGsfPath, sawSettingsIdPath;
    private static void identityPair() {
        if (sawGsfPath && sawSettingsIdPath)
            client(Client.reg_identity_pair_unknown);
    }
    public static void probeIdentityProvider(String text, String method) {
        if (providerProcess == 0 && clientProcess == 0 && otherProcess == 0) return;
        try {
            String s = text == null ? "" : text.toLowerCase(java.util.Locale.US);
            String m = method == null ? "" : method.toLowerCase(java.util.Locale.US);
            if (s.contains("com.google.android.gsf") || s.contains("gservices")) {
                sawGsfPath = true;
                client("call".equals(m) ? Client.reg_identity_gsf_call
                        : Client.reg_identity_gsf_query);
                identityPair();
            } else if (s.contains("android_id")) {
                sawSettingsIdPath = true;
                client(Client.reg_identity_settings_android_id);
                client(Client.reg_identity_settings_cache_miss);
                identityPair();
            } else if (s.contains("settings")) {
                client(Client.reg_identity_settings_other);
                client(Client.reg_identity_settings_cache_unknown);
            }
        } catch (RuntimeException | LinkageError ignored) { }
    }
    public static void probeAlarmSet() {
        Registration.probe(providerProcess > 0 ? Registration.C_ALARM_GMS :
                clientProcess > 0 ? Registration.C_ALARM_MUSE : Registration.C_ALARM_OTHER);
    }
    public static void probeWakeLockAcquire() {
        Registration.probe(providerProcess > 0 ? Registration.C_WAKE_GMS :
                clientProcess > 0 ? Registration.C_WAKE_MUSE : Registration.C_WAKE_OTHER);
    }
    // Classify only known API actions. A service bind is not proof of registration.
    public static boolean knownRegistrationAction(String action) {
        return "com.google.android.c2dm.intent.REGISTER".equals(action) ||
                "com.google.iid.TOKEN_REQUEST".equals(action) ||
                "com.google.android.gms.iid.MessengerCompat".equals(action);
    }
    public static boolean registration(String action, String target) {
        return "com.google.android.gms".equals(target) && knownRegistrationAction(action);
    }
    public static void afterBind(Runnable sample) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(sample,5000L);
        } catch (RuntimeException | LinkageError ignored) {}
    }
    public static void registrationResult(Object result) {
        client(result instanceof Number && ((Number)result).intValue() > 0 ?
                Client.registration_bind_ok : Client.registration_bind_refused);
    }
    public static boolean registrationBroadcast(String action) {
        return "com.google.android.c2dm.intent.REGISTRATION".equals(action) ||
                "com.google.android.c2dm.intent.REGISTER".equals(action) ||
                "com.google.iid.TOKEN_REQUEST".equals(action);
    }
    public static boolean isPush(String action) {
        return "com.google.android.c2dm.intent.RECEIVE".equals(action) ||
                "com.google.firebase.MESSAGING_EVENT".equals(action);
    }
    // Observe field presence only on the actual registration reply path.
    // A field name is not proof of a valid token or backend enrollment.
    private static volatile long lastReplyAt = -1;
    public static boolean replySince(long elapsed) { return lastReplyAt >= 0 && elapsed >= 0 && lastReplyAt >= elapsed; }
    public static void reply(android.content.Intent intent) {
        if (intent == null || !"com.google.android.c2dm.intent.REGISTRATION".equals(intent.getAction())) return;
        if (clientProcess == 0) return;
        Registration.signal(Registration.Step.app_reply);
        lastReplyAt = android.os.SystemClock.elapsedRealtime();
        client(Client.registration_response);
        try {
            int mask = (intent.hasExtra("registration_id") ? 1 : 0) |
                    (intent.hasExtra("error") ? 2 : 0) | (intent.hasExtra("unregistered") ? 4 : 0);
            if (mask == 1) Registration.signal(Registration.Step.id_field);
            if (mask == 2) Registration.signal(Registration.Step.error_field);
            if (mask == 4) Registration.signal(Registration.Step.removed_field);
            client(mask == 1 ? Client.registration_reply_id_field :
                    mask == 2 ? Client.registration_reply_error_field :
                    mask == 4 ? Client.registration_reply_removed_field :
                    mask == 0 ? Client.registration_reply_unknown : Client.registration_reply_ambiguous);
            // 1.3.88: registration result category. The error
            // string is classified only, never recorded; -19
            // AUTHENTICATION_FAILED gets its own enum.
            String err = mask == 2 ? intent.getStringExtra("error") : null;
            client(mask == 1 ? Client.reg_result_success
                    : err != null && err.contains("AUTHENTICATION_FAILED")
                            ? Client.reg_auth_failed
                    : mask == 2 ? Client.reg_result_other_error
                    : Client.reg_result_unknown);
        } catch (RuntimeException | LinkageError ignored) {
            client(Client.registration_reply_unreadable);
        }
    }
    public static void delivery(String action, boolean service) {
        if (clientProcess > 0 && "com.google.firebase.messaging.NEW_TOKEN".equals(action))
            Registration.signal(Registration.Step.new_token_event);
        if (!service) Registration.receiver(action,false);
        else if (clientProcess > 0 && isPush(action)) Registration.signal(Registration.Step.app_service);
        if ("com.google.firebase.INSTANCE_ID_EVENT".equals(action) ||
                "com.google.firebase.messaging.NEW_TOKEN".equals(action)) client(Client.token_event);
        if (isPush(action))
            client(service ? Client.push_service : Client.push_receiver);
    }
    public static void client(Client event) {
        if (providerProcess > 0) {
            if (event == Client.gms_bind_enter) Registration.signal(Registration.Step.gms_bind);
            if (event == Client.gms_bind_last) Registration.signal(Registration.Step.gms_release_last);
            if (event == Client.gms_bind_shared) Registration.signal(Registration.Step.gms_release_shared);
            if (event == Client.gms_grace_enter) Registration.signal(Registration.Step.gms_grace_enter);
            if (event == Client.gms_grace_rebind) Registration.signal(Registration.Step.gms_grace_rebind);
            if (event == Client.gms_grace_destroy) Registration.signal(Registration.Step.gms_grace_destroy);
        }
        String tag = event.name();
        boolean provider = tag.startsWith("gms_bind_") || tag.startsWith("gms_filtered_") || tag.startsWith("gms_grace_")
                || tag.startsWith("gms_kill_") || tag.startsWith("gms_conn_") || tag.startsWith("gms_wake_")
                || tag.startsWith("gms_alarm_") || tag.startsWith("gms_svc_")
                || tag.startsWith("gms_gsf_") || tag.startsWith("gms_gms_")
                || tag.startsWith("gms_bc_") || tag.startsWith("gms_net_") || tag.startsWith("reg_req_")
                || tag.startsWith("reg_msg_") || tag.startsWith("reg_id_")
                || tag.startsWith("reg_onbind_") || tag.startsWith("reg_reply_")
                || tag.startsWith("reg_fcm_") || tag.startsWith("reg_auth_")
                || tag.startsWith("reg_result_") || tag.startsWith("reg_identity_")
                || tag.startsWith("reg_vending_") || tag.startsWith("reg_checksig_")
                || tag.startsWith("reg_gsf_") || tag.startsWith("reg_gms_") || tag.startsWith("reg_checkin_")
                || tag.startsWith("reg_alarm_") || tag.startsWith("reg_job_")
                || tag.startsWith("reg_pi_");
        if (providerProcess != 0 && (event == Client.push_filtered_finished || event == Client.push_filtered_unfinished)) {
            client(event == Client.push_filtered_finished ? Client.gms_filtered_finished : Client.gms_filtered_unfinished);
            return;
        }
        // 1.3.67: a kill call can come from the GMS, Muse or another
        // guest process; record it under whichever guest this process
        // was identified as instead of dropping non-GMS callers. The
        // fallback is kill-only: other provider events must still be
        // dropped when this process is not the provider.
        int number = tag.startsWith("gms_kill_") || tag.startsWith("gms_svc_")
                || tag.startsWith("gms_gsf_") || tag.startsWith("gms_gms_")
                || tag.startsWith("gms_bc_") || tag.startsWith("gms_net_")
                || tag.startsWith("reg_req_") || tag.startsWith("reg_msg_")
                || tag.startsWith("reg_id_") || tag.startsWith("reg_onbind_")
                || tag.startsWith("reg_reply_") || tag.startsWith("reg_fcm_")
                || tag.startsWith("reg_auth_") || tag.startsWith("reg_result_")
                || tag.startsWith("reg_identity_")
                || tag.startsWith("reg_vending_") || tag.startsWith("reg_checksig_")
                || tag.startsWith("reg_gsf_") || tag.startsWith("reg_gms_") || tag.startsWith("reg_checkin_")
                || tag.startsWith("reg_alarm_") || tag.startsWith("reg_job_")
                || tag.startsWith("reg_pi_")
                ? (providerProcess != 0 ? providerProcess
                        : clientProcess != 0 ? clientProcess : otherProcess)
                : provider ? providerProcess : clientProcess;
        if (number == 0) return;
        try {
            long time = System.currentTimeMillis();
            int code = event.ordinal();
            Ring ring = tag.startsWith("back_") ? Ring.BACK :
                    tag.startsWith("push_") || tag.startsWith("notify_") || event == Client.token_event ||
                    event == Client.registration_response || tag.startsWith("registration_reply_") ? Ring.DELIVERY :
                    tag.startsWith("registration_") || tag.startsWith("reg_client_") ||
                    tag.startsWith("reg_unbind_") || tag.startsWith("reg_req_") ||
                    tag.startsWith("reg_msg_") || tag.startsWith("gms_net_") ||
                    tag.startsWith("reg_id_") || tag.startsWith("reg_onbind_") ||
                    tag.startsWith("reg_reply_") || tag.startsWith("reg_fcm_") ||
                    tag.startsWith("reg_auth_") || tag.startsWith("reg_result_") ||
                    tag.startsWith("reg_identity_") || tag.startsWith("reg_vending_") ||
                    tag.startsWith("reg_checksig_") || tag.startsWith("reg_gsf_") ||
                    tag.startsWith("reg_gms_") || tag.startsWith("reg_checkin_") ||
                    tag.startsWith("reg_alarm_") || tag.startsWith("reg_job_")
                || tag.startsWith("reg_pi_") ? Ring.REG :
                    provider ? Ring.PUSH : Ring.GUEST;
            synchronized (lastClient) {
                long elapsed = time - lastClient[code];
                if (elapsed >= 0 && elapsed < 1000 && ring == Ring.GUEST) return;
                // 1.3.81: repeated cancel records evicted every
                // other Delivery entry; merge repeats within
                // 60s in this process.
                if (elapsed >= 0 && elapsed < 60000
                        && (event == Client.notify_cancel_started
                            || event == Client.notify_cancel_stopped
                            // 1.3.82: alarm/wakelock churn flooded
                            // the PUSH ring and evicted .81
                            // reg_req evidence; merge repeats.
                            || event == Client.gms_alarm_interval_none
                            || event == Client.gms_bc_shadow_blocked
                            || event == Client.gms_bc_shadow_local
                            || event == Client.gms_wake_pass
                            || event == Client.gms_wake_swallowed
                            || event == Client.reg_checkin_alarm_forward
                            || event == Client.reg_checkin_alarm_swallowed_other
                            // 1.3.93: category twins of the above
                            // merge the same way so alarm/job churn
                            // cannot evict fired/run evidence.
                            || (event.ordinal() >= Client.reg_alarm_fwd_checkin.ordinal()
                                    && event.ordinal() <= Client.reg_alarm_delay_unknown.ordinal())
                            || (event.ordinal() >= Client.reg_job_sched_checkin.ordinal()
                                    && event.ordinal() <= Client.reg_job_sched_unknown.ordinal())
                            // 1.3.95: PI creation can churn; the
                            // cumulative counter keeps the total.
                            || (event.ordinal() >= Client.reg_pi_create_bc_checkin.ordinal()
                                    && event.ordinal() <= Client.reg_pi_create_act_unknown.ordinal()))) return;
                lastClient[code] = time;
            }
            WRITER.execute(() -> {
                try (RandomAccessFile data = new RandomAccessFile(clientFile(BlackBoxCore.getContext(),ring),"rw");
                     java.nio.channels.FileLock lock = writerLock(data)) {
                    if (lock == null) return;
                    int at = data.length() >= 4 ? data.readInt() : 0;
                    if (at < 0 || at >= ring.cap) at = 0;
                    data.seek(4L+16L*at);
                    data.writeLong(time);
                    data.writeInt(number);
                    data.writeInt(code);
                    data.seek(0);
                    data.writeInt((at+1)%ring.cap);
                } catch (Exception | LinkageError ignored) {}
            });
        } catch (RuntimeException | LinkageError ignored) {}
    }
    // Only on WRITER. A GMS callback and the guest frequently append at the
    // same instant. Limit contention waits and never block the UI or Binder.
    static java.nio.channels.FileLock writerLock(RandomAccessFile data)
            throws java.io.IOException, InterruptedException {
        for (int i = 0; i < 4; i++) {
            if (i != 0) Thread.sleep(i);
            try {
                java.nio.channels.FileLock lock = data.getChannel().tryLock();
                if (lock != null) return lock;
            } catch (java.nio.channels.OverlappingFileLockException busy) { }
        }
        return null;
    }

    private static File clientFile(Context ctx, Ring ring) {
        return new File(ctx.getNoBackupFilesDir(),ring.file);
    }
    private static String guestReport(Context ctx) {
        return readRing(ctx,Ring.GUEST) + readRing(ctx,Ring.BACK) + readRing(ctx,Ring.DELIVERY) + readRing(ctx,Ring.PUSH) + readRing(ctx,Ring.REG);
    }
    // Copy only the bounded journal under its lock. Formatting timestamps
    // while holding it can outlast the writer's short contention budget.
    static java.nio.ByteBuffer snapshot(File file, int max) throws IOException {
        try (RandomAccessFile data = new RandomAccessFile(file, "r");
             java.nio.channels.FileLock lock = data.getChannel().tryLock(0, Long.MAX_VALUE, true)) {
            if (lock == null) return null;
            byte[] bytes = new byte[(int) Math.min(data.length(), max)];
            data.readFully(bytes);
            return java.nio.ByteBuffer.wrap(bytes);
        }
    }

    private static String readRing(Context ctx, Ring ring) {
        long now = System.currentTimeMillis();
        try {
            java.nio.ByteBuffer data = snapshot(clientFile(ctx,ring), 4 + 16 * ring.cap);
            if (data == null || data.limit() < 4) return "";
            int at = data.getInt();
            if (at < 0 || at >= ring.cap) return "";
            StringBuilder result = new StringBuilder();
            Client[] events = Client.values();
            int count = 0;
            for (int i=1; i<=ring.cap && count<ring.cap; i++) {
                long pos = 4L+16L*((ring.cap+at-i)%ring.cap);
                if (data.limit() < pos+16) continue;
                data.position((int)pos);
                long time = data.getLong();
                int number = data.getInt(), code = data.getInt();
                if (time <= now-86400000L || time>now || number<1 || number>999999 ||
                        code<0 || code>=events.length) continue;
                if (count++ == 0) result.append("\n\n" + ring.title + " checks · newest recorded first");
                result.append("\n").append(stamp(now,time,true)).append("  P")
                        .append(number).append(" ").append(events[code].name());
            }
            return result.toString();
        } catch (Exception | LinkageError ignored) { return ""; }
    }

    public static void attempted() {
        client(Client.notify_called);
        MuseEvidence.post();
        try (FileOutputStream out = new FileOutputStream(attemptFile(BlackBoxCore.getContext()))) {
            out.write(1);
        } catch (Exception ignored) { }
    }

    private static File setupFile(Context context) {
        return new File(context.getNoBackupFilesDir(),"notification-channel-ipc-failure");
    }
    public static void setupFailed() {
        try (FileOutputStream out = new FileOutputStream(setupFile(BlackBoxCore.getContext()))) {
            out.write(1);
        } catch (Exception ignored) { }
    }

    public static void ipcFailed() {
        client(Client.notify_ipc_error);
        try (FileOutputStream out = new FileOutputStream(ipcFile(BlackBoxCore.getContext()))) {
            out.write(1);
        } catch (Exception ignored) { }
    }

    public static String recent(Context context) { return render(context,false); }
    // 1.3.92: checkin summary at the top of the diagnostics
    // export so one export judges the whole trigger chain
    // without logcat. Counts are 24h ring entries (REG+PUSH);
    // deduped probes undercount by design. Categories only.
    private static int[] ringCounts(Context ctx) {
        int[] counts = new int[Client.values().length];
        long now = System.currentTimeMillis();
        for (Ring ring : new Ring[]{Ring.REG, Ring.PUSH}) {
            try (RandomAccessFile data = new RandomAccessFile(clientFile(ctx, ring), "r");
                 java.nio.channels.FileLock lock = data.getChannel().tryLock(0, Long.MAX_VALUE, true)) {
                if (lock == null) continue;
                for (int i = 0; i < ring.cap; i++) {
                    long pos = 4L + 16L * i;
                    if (data.length() < pos + 16) continue;
                    data.seek(pos);
                    long time = data.readLong();
                    data.readInt();
                    int code = data.readInt();
                    if (time <= now - 86400000L || time > now) continue;
                    if (code >= 0 && code < counts.length) counts[code]++;
                }
            } catch (Exception | LinkageError ignored) { }
        }
        return counts;
    }
    private static String checkinSummary(Context ctx) {
        int[] c = ringCounts(ctx);
        int[] cc = readCheckinCounters(ctx);
        synchronized (ccPending) {
            for (int i = 0; i < CC_COUNT; i++)
                cc[i] = (int) Math.min(Integer.MAX_VALUE,
                        (long) cc[i] + ccPending[i]);
        }
        String ccEpoch = checkinCountersEpoch > 0
                ? new java.text.SimpleDateFormat(
                        "yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                        .format(new java.util.Date(checkinCountersEpoch))
                : "no events yet";
        java.util.function.IntFunction<String> cat4 = base ->
                cc[base] + "/" + cc[base+1] + "/" + cc[base+2]
                        + "/" + cc[base+3];
        String cumulative =
            "\ncumulative checkin counters since " + ccEpoch
            + " (1.3.95+, persistent; judge by pi create + cumulative fired,"
            + " fwd cat may stay unknown)"
            + "\ncum pi create bc/svc/act cat checkin/mcs/other/unknown = "
            + cat4.apply(CC_PI_BC) + " · " + cat4.apply(CC_PI_SVC)
            + " · " + cat4.apply(CC_PI_ACT)
            + "\ncum alarm fwd cat = " + cat4.apply(CC_FWD)
            + " · fired svc cat = " + cat4.apply(CC_SVC_FIRED)
            + " · fired bc cat = " + cat4.apply(CC_BC_FIRED)
            + "\ncum job run cat = " + cat4.apply(CC_JOB_RUN)
            + " · svc checkin bind/start = " + cc[CC_SVC_CHECKIN_BIND]
            + "/" + cc[CC_SVC_CHECKIN_START]
            + "\ncum checkin trigger sent/fail/skip = "
            + cc[CC_TRIGGER_SENT] + "/" + cc[CC_TRIGGER_FAIL]
            + "/" + cc[CC_TRIGGER_SKIP]
            + " (1.3.96+ active android.server.checkin.CHECKIN)"
            + "\ncum trigger fail reason no_receiver/process_not_up/"
            + "shadow_null/exception/remote = "
            + cc[CC_TRIGGER_FAIL_NO_RECEIVER] + "/"
            + cc[CC_TRIGGER_FAIL_PROCESS_NOT_UP] + "/"
            + cc[CC_TRIGGER_FAIL_SHADOW_NULL] + "/"
            + cc[CC_TRIGGER_FAIL_EXCEPTION] + "/"
            + cc[CC_TRIGGER_FAIL_REMOTE]
            + "\ncum trigger explicit sent/not_sent = "
            + cc[CC_TRIGGER_EXPLICIT_SENT] + "/"
            + cc[CC_TRIGGER_EXPLICIT_NO_COMPONENT]
            + "\ncum daemon_dead/loop_guard/phenotype_svc = "
            + cc[CC_DAEMON_DEAD] + "/" + cc[CC_BC_LOOP_GUARD]
            + "/" + cc[CC_SVC_CHECKIN_PHENOTYPE]
            + " (1.4.1+; svc checkin start incl. phenotype)"
            + "\ncum trigger wait waiting/process_up/timeout = "
            + cc[CC_TRIGGER_WAITING] + "/"
            + cc[CC_TRIGGER_PROCESS_UP] + "/"
            + cc[CC_TRIGGER_WAIT_TIMEOUT]
            + "\ncum inventory_parcel_too_large/skip_not_installed/"
            + "skip_cooldown/activity_marker = "
            + cc[CC_INVENTORY_PARCEL_TOO_LARGE] + "/"
            + cc[CC_TRIGGER_SKIP_NOT_INSTALLED] + "/"
            + cc[CC_TRIGGER_SKIP_COOLDOWN] + "/"
            + cc[CC_TRIGGER_ACTIVITY_MARKER]
            + " (1.4.2+)"
            + "\ncum gservices op query/write/call = "
            + cc[CC_GSF_QUERY] + "/" + cc[CC_GSF_WRITE] + "/"
            + cc[CC_GSF_CALL]
            + " · key android_id/security_token/checkin_enabled/"
            + "checkin_other/unknown = "
            + cc[CC_GSF_KEY_ANDROID_ID] + "/"
            + cc[CC_GSF_KEY_SECURITY_TOKEN] + "/"
            + cc[CC_GSF_KEY_CHECKIN_ENABLED] + "/"
            + cc[CC_GSF_KEY_CHECKIN_OTHER] + "/"
            + cc[CC_GSF_KEY_UNKNOWN]
            + " · result null/nonnull/error = "
            + cc[CC_GSF_RESULT_NULL] + "/"
            + cc[CC_GSF_RESULT_NONNULL] + "/"
            + cc[CC_GSF_RESULT_ERROR]
            + "\ncum dns google ok/err · checkin_host = "
            + cc[CC_DNS_GOOGLE_OK] + "/" + cc[CC_DNS_GOOGLE_ERR]
            + " · " + cc[CC_DNS_CHECKIN_HOST]
            + " (1.4.3+ observed only; zero = not observed "
            + "through proxy, not proof of absence)"
            + "\ncum secret_code sent/fail = "
            + cc[CC_SECRET_SENT] + "/" + cc[CC_SECRET_FAIL]
            + " · android_id present/missing/unknown = "
            + cc[CC_ANDROID_ID_PRESENT] + "/"
            + cc[CC_ANDROID_ID_ABSENT] + "/"
            + cc[CC_ANDROID_ID_UNKNOWN]
            + " · gsf route guest/host/same/null = "
            + cc[CC_GSF_ROUTE_GUEST] + "/" + cc[CC_GSF_ROUTE_HOST]
            + "/" + cc[CC_GSF_ROUTE_SAME] + "/"
            + cc[CC_GSF_ROUTE_NULL]
            + " (1.4.4+; gsf route is the positive control "
            + "for gservices zero)"
            + "\ncum secret_code fail reason no_receiver"
            + "/process_not_up/shadow_null/security/exception = "
            + cc[CC_SECRET_FAIL_NO_RECEIVER] + "/"
            + cc[CC_SECRET_FAIL_PROCESS_NOT_UP] + "/"
            + cc[CC_SECRET_FAIL_SHADOW_NULL] + "/"
            + cc[CC_SECRET_FAIL_SECURITY] + "/"
            + cc[CC_SECRET_FAIL_EXCEPTION]
            + " (1.4.6+)"
            + "\ncum secret delivery carrier/daemon_empty"
            + "/no_process/queued/exception = "
            + cc[CC_SECRET_CARRIER] + "/"
            + cc[CC_SECRET_DAEMON_EMPTY] + "/"
            + cc[CC_SECRET_DAEMON_NO_PROCESS] + "/"
            + cc[CC_SECRET_DAEMON_QUEUED] + "/"
            + cc[CC_SECRET_DAEMON_EXCEPTION]
            + " · guest cnf/instantiate/enter/return/throw = "
            + cc[CC_SECRET_GUEST_CNF] + "/"
            + cc[CC_SECRET_GUEST_INSTANTIATE] + "/"
            + cc[CC_SECRET_GUEST_ENTER] + "/"
            + cc[CC_SECRET_GUEST_RETURN] + "/"
            + cc[CC_SECRET_GUEST_THROW]
            + " (1.4.7+; carrier proves proxy receipt, queued"
            + " proves daemon scheduleReceiver returned,"
            + " enter/return prove receiver ran)"
            + "\ncum implicit delivery queued/enter/return"
            + "/load_fail = "
            + cc[CC_IMPLICIT_DAEMON_QUEUED] + "/"
            + cc[CC_IMPLICIT_GUEST_ENTER] + "/"
            + cc[CC_IMPLICIT_GUEST_RETURN] + "/"
            + cc[CC_IMPLICIT_GUEST_LOAD_FAIL]
            + " (1.4.7+ control)"
            + "\ncum presence applied/failed/skipped_off = "
            + cc[CC_PRESENCE_APPLIED] + "/"
            + cc[CC_PRESENCE_FAILED] + "/"
            + cc[CC_PRESENCE_SKIPPED]
            + " (1.4.7+; default on, Settings toggle)"
            + "\ncum presence fail reason cnf/no_method"
            + "/no_instance/access/invoke/other = "
            + cc[CC_PRESENCE_FAIL_CNF] + "/"
            + cc[CC_PRESENCE_FAIL_NO_METHOD] + "/"
            + cc[CC_PRESENCE_FAIL_NO_INSTANCE] + "/"
            + cc[CC_PRESENCE_FAIL_ACCESS] + "/"
            + cc[CC_PRESENCE_FAIL_INVOKE] + "/"
            + cc[CC_PRESENCE_FAIL_OTHER]
            + " · scan_candidates = "
            + cc[CC_PRESENCE_SCAN_CANDIDATES]
            + " (1.4.8+; flexible reflection + dex scan)"
            + "\nPresence candidates (1.9.8 budgeted; push origin metadata/"
            + "string categories only, one deduped copy):\n"
            + museLifecycleForSummary(ctx)
            + presenceCandidatesForSummary(ctx);
        java.util.function.IntFunction<Integer> n =
                code -> c[code];
        return "Checkin summary 24h ring counts (deduped probes undercount)"
            + "\nalarm forward/fail/swallowed_other/fired/fired_other = "
            + n.apply(Client.reg_checkin_alarm_forward.ordinal()) + "/"
            + n.apply(Client.reg_checkin_alarm_fail.ordinal()) + "/"
            + n.apply(Client.reg_checkin_alarm_swallowed_other.ordinal()) + "/"
            + n.apply(Client.reg_checkin_alarm_fired.ordinal()) + "/"
            + n.apply(Client.reg_checkin_alarm_fired_other.ordinal())
            + " · alarm set gms wakeup = "
            + n.apply(Client.gms_alarm_wakeup.ordinal())
            + "\njob schedule/blocked/fail/run = "
            + n.apply(Client.reg_checkin_job_schedule.ordinal()) + "/"
            + n.apply(Client.reg_checkin_job_blocked.ordinal()) + "/"
            + n.apply(Client.reg_checkin_job_fail.ordinal()) + "/"
            + n.apply(Client.reg_checkin_job_run.ordinal())
            // 1.3.93: precise categories, checkin/mcs/other/unknown.
            + "\nalarm fwd cat checkin/mcs/other/unknown = "
            + n.apply(Client.reg_alarm_fwd_checkin.ordinal()) + "/"
            + n.apply(Client.reg_alarm_fwd_mcs.ordinal()) + "/"
            + n.apply(Client.reg_alarm_fwd_other.ordinal()) + "/"
            + n.apply(Client.reg_alarm_fwd_unknown.ordinal())
            + " · delay due/<1m/1-10m/10-60m/>60m/unknown = "
            + n.apply(Client.reg_alarm_delay_due.ordinal()) + "/"
            + n.apply(Client.reg_alarm_delay_lt1m.ordinal()) + "/"
            + n.apply(Client.reg_alarm_delay_1_10m.ordinal()) + "/"
            + n.apply(Client.reg_alarm_delay_10_60m.ordinal()) + "/"
            + n.apply(Client.reg_alarm_delay_gt60m.ordinal()) + "/"
            + n.apply(Client.reg_alarm_delay_unknown.ordinal())
            + "\nalarm fired svc cat checkin/mcs/other/unknown = "
            + n.apply(Client.reg_alarm_svc_fired_checkin.ordinal()) + "/"
            + n.apply(Client.reg_alarm_svc_fired_mcs.ordinal()) + "/"
            + n.apply(Client.reg_alarm_svc_fired_other.ordinal()) + "/"
            + n.apply(Client.reg_alarm_svc_fired_unknown.ordinal())
            + " · bc cat = "
            + n.apply(Client.reg_alarm_bc_fired_checkin.ordinal()) + "/"
            + n.apply(Client.reg_alarm_bc_fired_mcs.ordinal()) + "/"
            + n.apply(Client.reg_alarm_bc_fired_other.ordinal()) + "/"
            + n.apply(Client.reg_alarm_bc_fired_unknown.ordinal())
            + "\njob sched cat checkin/mcs/other/unknown = "
            + n.apply(Client.reg_job_sched_checkin.ordinal()) + "/"
            + n.apply(Client.reg_job_sched_mcs.ordinal()) + "/"
            + n.apply(Client.reg_job_sched_other.ordinal()) + "/"
            + n.apply(Client.reg_job_sched_unknown.ordinal())
            + " · run cat = "
            + n.apply(Client.reg_job_run_checkin.ordinal()) + "/"
            + n.apply(Client.reg_job_run_mcs.ordinal()) + "/"
            + n.apply(Client.reg_job_run_other.ordinal()) + "/"
            + n.apply(Client.reg_job_run_unknown.ordinal())
            + "\nsvc checkin bind/start blocked = "
            + n.apply(Client.gms_svc_checkin_bind.ordinal()) + "/"
            + n.apply(Client.gms_svc_checkin_start.ordinal()) + " "
            + n.apply(Client.gms_svc_blocked_checkin.ordinal())
            + " · bc checkin/mcs send = "
            + n.apply(Client.gms_bc_checkin_send.ordinal()) + "/"
            + n.apply(Client.gms_bc_mcs_send.ordinal())
            + "\ngsf route guest/host_fallback/null/same_process = "
            + n.apply(Client.reg_gsf_route_guest.ordinal()) + "/"
            + n.apply(Client.reg_gsf_route_host_fallback.ordinal()) + "/"
            + n.apply(Client.reg_gsf_route_null.ordinal()) + "/"
            + n.apply(Client.reg_gsf_route_same_process.ordinal())
            + " · gms_reset done/fail/skip = "
            + n.apply(Client.reg_gms_reset_done.ordinal()) + "/"
            + n.apply(Client.reg_gms_reset_fail.ordinal()) + "/"
            + n.apply(Client.reg_gms_reset_skip.ordinal())
            + "\nauth_failed = " + n.apply(Client.reg_auth_failed.ordinal())
            + " · result success/other/unknown = "
            + n.apply(Client.reg_result_success.ordinal()) + "/"
            + n.apply(Client.reg_result_other_error.ordinal()) + "/"
            + n.apply(Client.reg_result_unknown.ordinal())
            + " · fcm_avail ok/missing/disabled/error = "
            + n.apply(Client.reg_fcm_avail_ok.ordinal()) + "/"
            + n.apply(Client.reg_fcm_avail_missing.ordinal()) + "/"
            + n.apply(Client.reg_fcm_avail_disabled.ordinal()) + "/"
            + n.apply(Client.reg_fcm_avail_error.ordinal())
            + "\nnet dns iid/fcm/mcs/google/other = "
            + n.apply(Client.gms_net_dns_iid.ordinal()) + "/"
            + n.apply(Client.gms_net_dns_fcm.ordinal()) + "/"
            + n.apply(Client.gms_net_dns_mcs.ordinal()) + "/"
            + n.apply(Client.gms_net_dns_google.ordinal()) + "/"
            + n.apply(Client.gms_net_dns_other.ordinal())
            + " · dns final ok/empty/error = "
            + n.apply(Client.gms_net_dns_final_ok.ordinal()) + "/"
            + n.apply(Client.gms_net_dns_final_empty.ordinal()) + "/"
            + n.apply(Client.gms_net_dns_final_error.ordinal())
            + "\ntoken state unknown unless NEW_TOKEN below · identity checkin start/bind/bc = "
            + n.apply(Client.reg_identity_checkin_start.ordinal()) + "/"
            + n.apply(Client.reg_identity_checkin_bind.ordinal()) + "/"
            + n.apply(Client.reg_identity_checkin_broadcast.ordinal())
            + cumulative
            + "\n";
    }
    public static String diagnostics(Context context) {
        // 1.3.99: guest/host GMS component inventory right
        // after the checkin summary, before the event rings.
        return checkinSummary(context)
                + MuseEvidence.report(context,true) + MuseEvidence.report(context,false) + "\n"
                + GmsComponentInventory.report(context) + "\n"
                + render(context,true) + guestReport(context);
    }
    static String stamp(long now,long time,boolean precise) {
        if (!precise) return Math.max(0L,now/60000L-time/60000L)+"m";
        java.text.SimpleDateFormat date = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",java.util.Locale.US);
        date.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return date.format(new java.util.Date(time));
    }
    private static String render(Context context, boolean precise) {
        ArrayDeque<Entry> entries = read(file(context));
        if (!precise) while (entries.size() > 16) entries.removeFirst();
        StringBuilder text = new StringBuilder();
        long now = System.currentTimeMillis();
        long failure = ipcFile(context).lastModified();
        if (failure <= 0 || failure > now || failure < now-86400000L) failure = 0;
        while (!entries.isEmpty() || failure != 0) {
            if (text.length() != 0) text.append('\n');
            if (failure != 0 && (entries.isEmpty() || entries.peekLast().time <= failure)) {
                text.append(stamp(now,failure,precise)).append("  ipc_failed");
                failure = 0;
                continue;
            }
            Entry e = entries.removeLast();
            text.append(stamp(now,e.time,precise)).append("  ").append(
                    e.event == Event.cancelled ? "cancel_requested" :
                    e.event == Event.cleared ? "clear_requested" : e.event.name());
            if (!e.alias.isEmpty()) text.append(" · ").append(e.alias);
            if (precise && !e.detail.isEmpty()) text.append(" ").append((e.event == Event.exit_signal || e.event == Event.gms_exit_signal) ? signalDetail(e.detail) : e.detail);
        }
        long setup = setupFile(context).lastModified();
        if (setup > 0 && setup <= now && setup >= now-86400000L)
            text.insert(0,"Last channel_ipc_failed (any profile) " + stamp(now,setup,precise) +
                    (precise ? "" : " ago") + "\n");
        long attempt = attemptFile(context).lastModified();
        if (attempt > 0 && attempt <= now && attempt >= now-86400000L)
            text.insert(0,"Last app request (any profile) " + stamp(now,attempt,precise) +
                    (precise ? "" : " ago") + "\n\n");
        return text.length() == 0 ? "No recent events" : text.toString();
    }
}
