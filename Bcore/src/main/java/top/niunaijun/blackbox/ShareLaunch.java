package top.niunaijun.blackbox;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.os.BadParcelableException;
import android.os.RemoteException;
import android.widget.Toast;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.UndeclaredThrowableException;

import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.utils.Reflector;

/** A guest text share must retain its original chooser and caller's result channel. */
public final class ShareLaunch {
    private ShareLaunch() {}

    enum Stage {
        chooser_request, send_request, launch_returned, no_handler, access_denied,
        invalid_parcel, invalid_argument, service_error, launch_error, other_share,
        system_call, system_accepted, system_reused, system_rejected,
        system_returned, system_threw, virtual_route, sender_paused, sender_resumed,
        caller_host, caller_guest_fixed, caller_unknown, host_tag_changed,
        grants_none, grants_outer, grants_inner, grants_both, grants_unknown,
        denied_caller, denied_attribution, denied_uri, denied_component,
        denied_user, denied_options, denied_other,
        text_preview_removed, text_grants_removed, share_original, web_request, web_targeted, web_system, web_preserved, web_missing_target,
        web_result, web_type, web_flags, web_identifier, web_category, web_local,
        web_internal, web_auth, web_encoding, web_changed, web_unknown, web_compat_flags, web_public_post, web_virtual_rejected,
        web_non_browser, web_default_only, web_both_required, web_no_match, web_browser_retry,
        camera_request, camera_original, camera_bridge, camera_permission, camera_denied,
        camera_dispatched, camera_unavailable, camera_failed, camera_cancelled,
        camera_empty, camera_copy_failed, camera_saved, camera_preview,
        camera_output_request, camera_preview_request, camera_result_ok,
        camera_review_file, camera_review_accept, camera_review_drop,
        camera_bitmap_only, camera_invalid_image, camera_target_unavailable,
        camera_target_unsafe, camera_write_failed, camera_target_changed
    }

    private static boolean implicit(Intent intent) {
        return intent != null && intent.getComponent() == null && intent.getPackage() == null
                && intent.getSelector() == null && intent.getData() == null;
    }

    private static boolean text(Intent intent) {
        return implicit(intent) && Intent.ACTION_SEND.equals(intent.getAction())
                && "text/plain".equalsIgnoreCase(intent.getType())
                && intent.hasExtra(Intent.EXTRA_TEXT) && !intent.hasExtra(Intent.EXTRA_STREAM);
    }

    // Only Android's own implicit chooser wrapping an implicit, plain text SEND.
    // Never grant access to a guest provider or select a recipient.
    public static boolean systemChooser(Intent intent) {
        if (intent == null || !Intent.ACTION_CHOOSER.equals(intent.getAction())
                || !"com.facebook.aura".equals(BActivityThread.getAppPackageName())) return false;
        try {
            if (!implicit(intent) || intent.hasExtra("_B_|_target_")) return false;
            Object target = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            return target instanceof Intent && text((Intent)target);
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    // Android 11+ IActivityTaskManager.startActivity. Do not scan arbitrary
    // String arguments (e.g. attribution tags) for something resembling a package.
    public static boolean attribute(Intent intent, Method method, Object[] args) {
        Attempt a = current.get();
        if (a == null || a.intent != intent || !systemChooser(intent)) return false;
        try {
            Class<?>[] types = method.getParameterTypes();
            if (android.os.Build.VERSION.SDK_INT >= 30 && "startActivity".equals(method.getName()) &&
                    types.length >= 4 && types.length == args.length && types[1] == String.class &&
                    types[2] == String.class && types[3] == Intent.class && args[3] == intent) {
                String host = BlackBoxCore.getHostPkg();
                boolean guest = "com.facebook.aura".equals(args[1]);
                if (host != null && !host.isEmpty() && (guest || host.equals(args[1]))) {
                    // Never forward a guest feature name as a host attribution.
                    String tag = args[2] == null ? null : BlackBoxCore.getContext().getAttributionTag();
                    boolean change = !java.util.Objects.equals(args[2],tag);
                    args[1] = host;
                    a.attributed = true;
                    args[2] = tag;
                    a.note(guest ? Stage.caller_guest_fixed : Stage.caller_host);
                    if (change) a.note(Stage.host_tag_changed);
                    return true;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {}
        a.note(Stage.caller_unknown);
        return false;
    }

    private static Stage grants(Intent outer) {
        try {
            int mask = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
            boolean outside = (outer.getFlags() & mask) != 0;
            Intent inner = Intent.ACTION_CHOOSER.equals(outer.getAction()) ?
                    (Intent) outer.getParcelableExtra(Intent.EXTRA_INTENT) : null;
            boolean inside = inner != null && (inner.getFlags() & mask) != 0;
            return outside ? (inside ? Stage.grants_both : Stage.grants_outer)
                    : (inside ? Stage.grants_inner : Stage.grants_none);
        } catch (RuntimeException ignored) { return Stage.grants_unknown; }
    }

    // Advisory bucketing only. Never write the exception, even in debug builds.
    private static Stage denial(Throwable t) {
        try {
            for (int i = 0; i < 8 && t != null; i++, t=t.getCause()) {
                if (!(t instanceof SecurityException)) continue;
                String m = t.getMessage();
                if (m == null || m.length() > 8192) break;
                m = m.toLowerCase(java.util.Locale.ROOT);
                if (m.contains("attribution") || m.contains("featureid")) return Stage.denied_attribution;
                if (m.contains("granturi") || m.contains("uri permission") || m.contains("content://") ||
                        m.contains("granting uri")) return Stage.denied_uri;
                if (m.contains("calling package") || m.contains("callingpackage") ||
                        m.contains("does not belong") || m.contains("does not match") ||
                        m.contains("not owned by uid") || m.contains("not in uid")) return Stage.denied_caller;
                if (m.contains("not exported") || m.contains("permission denial: starting")) return Stage.denied_component;
                if (m.contains("across_users") || m.contains("cross-user")) return Stage.denied_user;
                if (m.contains("activityoptions") || m.contains("launchdisplay")) return Stage.denied_options;
                break;
            }
        } catch (RuntimeException ignored) {}
        return Stage.denied_other;
    }

    private static Stage failure(Throwable error) {
        // Reflector and dynamic proxies add checked wrappers. Only peel these
        // wrappers. Do not treat arbitrary application exceptions as denials.
        for (int depth = 0; error != null && depth < 8; depth++) {
            if (error instanceof SecurityException) return Stage.access_denied;
            if (error instanceof ActivityNotFoundException) return Stage.no_handler;
            if (error instanceof BadParcelableException) return Stage.invalid_parcel;
            if (error instanceof IllegalArgumentException) return Stage.invalid_argument;
            if (error instanceof RemoteException) return Stage.service_error;
            if (error.getClass() != Exception.class && !(error instanceof InvocationTargetException)
                    && !(error instanceof UndeclaredThrowableException)) break;
            error = error.getCause();
        }
        return Stage.launch_error;
    }

    private static boolean web(Intent i) {
        if (i == null || !Intent.ACTION_VIEW.equals(i.getAction())) return false;
        try {
            String data = i.getDataString();
            if (data == null || data.length() > 8192) return false;
            java.net.URI uri = new java.net.URI(data);
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getRawUserInfo() == null;
        } catch (java.net.URISyntaxException | RuntimeException ignored) { return false; }
    }

    // Never relax explicit targets, selectors, attachment grants, Custom Tabs or auth extras.
    public static boolean plainWeb(Intent i) {
        if (!web(i) || !"com.facebook.aura".equals(BActivityThread.getAppPackageName())) return false;
        int grants = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
        return i.getPackage() == null && i.getComponent() == null && i.getSelector() == null &&
                i.getClipData() == null && i.getType() == null && (i.getFlags() & grants) == 0 &&
                i.getExtras() == null;
    }

    // Every execStartActivity overload puts the original Intent in slot 4.
    public static Instrumentation.ActivityResult invoke(Reflector method, Instrumentation base, Object[] args)
            throws Exception {
        Intent intent = (Intent)args[4];
        String action = intent == null ? null : intent.getAction();
        boolean chooser = Intent.ACTION_CHOOSER.equals(action);
        boolean link = web(intent);
        if ((!chooser && !link && !Intent.ACTION_SEND.equals(action))
                || !"com.facebook.aura".equals(BActivityThread.getAppPackageName())) {
            return method.callByCaller(base,args);
        }
        Attempt prior = current.get();
        Attempt attempt = new Attempt(intent);
        current.set(attempt);
        try {
            boolean eligible;
            try { eligible = link ? plainWeb(intent) : chooser ? systemChooser(intent) : text(intent); }
            catch (RuntimeException malformed) { eligible = false; }
            attempt.plainLink = link && eligible;
            if (link) attempt.note(eligible ? Stage.web_request : Stage.web_targeted);
            else attempt.note(!eligible ? Stage.other_share : chooser ? Stage.chooser_request : Stage.send_request);
            if (eligible && !link) attempt.note(grants(intent));
            try {
                Instrumentation.ActivityResult result = method.callByCaller(base,args);
                attempt.note(Stage.launch_returned);
                Object sender = args[3] instanceof Activity ? args[3] : args[0];
                if (result == null && attempt.accepted && sender instanceof Activity) {
                    senderStarted((Activity)sender,attempt);
                }
                return result;
            } catch (Exception wrapped) {
                Stage reason = failure(wrapped);
                if (!link && reason == Stage.access_denied) attempt.note(denial(wrapped));
                attempt.note(reason);
                if (!eligible || reason == Stage.launch_error ||
                        (link && reason != Stage.no_handler && reason != Stage.access_denied)) throw wrapped;
                // Terminal failure. Never re-dispatch a share or loop on a missing browser.
                try {
                    Toast.makeText(BlackBoxCore.getContext(), link ? "Could not open this link." : "Could not open the share sheet.",
                            Toast.LENGTH_SHORT).show();
                } catch (RuntimeException ignored) {}
                return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED,null);
            }
        } finally {
            if (prior == null) current.remove(); else current.set(prior);
        }
    }

    // Match only the exact share inside this instrumentation call. Android's
    // start result is evidence of dispatch, not proof that UI was visible.
    public static Object dispatch(Intent intent, Method method, Object receiver, Object[] args)
            throws Throwable {
        Attempt a = current.get();
        if (a == null || a.intent != intent) return method.invoke(receiver,args);
        Object[] call = args;
        if (a.attributed && args.length >= 4 && args[3] == intent &&
                BlackBoxCore.getHostPkg().equals(args[1]) && systemChooser(intent)) {
            Intent clean = TextChooser.withoutPreview(intent);
            if (clean != intent) {
                call = args.clone();
                call[3] = clean;
                a.note(intent.getClipData() != null ? Stage.text_preview_removed : Stage.text_grants_removed);
            } else a.note(Stage.share_original);
        }
        a.note(Stage.system_call);
        try {
            Object result = method.invoke(receiver,call);
            int code = result instanceof Integer ? (Integer)result : Integer.MAX_VALUE;
            a.accepted = code == 0 || code == 2 || code == 3;
            a.note(code < 0 ? Stage.system_rejected : code == 0 ? Stage.system_accepted :
                    a.accepted ? Stage.system_reused : Stage.system_returned);
            return result;
        } catch (Throwable error) {
            a.note(Stage.system_threw);
            throw error;
        }
    }

    static boolean currentWeb(Intent intent) {
        Attempt a = current.get();
        return a != null && a.intent == intent && a.plainLink;
    }

    static void webReason(Intent intent, Stage reason) {
        if (currentWeb(intent)) current.get().note(reason);
    }

    public static void webDecision(Intent intent, boolean external) {
        if (currentWeb(intent)) current.get().note(external ? Stage.web_system : Stage.web_preserved);
    }

    // A negative AMS result must not be reported to the sender as a successful launch.
    public static void virtualResult(Intent intent, int result) {
        if (result < 0 && currentWeb(intent)) {
            current.get().note(Stage.web_virtual_rejected);
            throw new ActivityNotFoundException();
        }
    }

    public static void virtualRoute(Intent intent) {
        Attempt a = current.get();
        if (a != null && a.intent == intent) a.note(Stage.virtual_route);
    }

    private static final ThreadLocal<Attempt> current = new ThreadLocal<>();
    private static volatile int process;
    private static final java.util.concurrent.atomic.AtomicInteger sequence =
            new java.util.concurrent.atomic.AtomicInteger();

    public static void setProcessNumber(int number) {
        process = number > 0 && number <= 999999 ? number : 0;
    }

    private static final class Attempt {
        final int number = 1 + (sequence.getAndIncrement() & 0x7fffffff) % 999999;
        final int owner = process;
        final Intent intent;
        boolean accepted, attributed, plainLink;
        Attempt(Intent intent) { this.intent = intent; }
        void note(Stage stage) { record(stage,owner,number); }
    }

    // No strong reference to the Activity or the Intent survives launch.
    private static WeakReference<Activity> sender;
    private static int senderOwner, senderNumber;
    private static long since;
    private static boolean paused;

    private static synchronized void senderStarted(Activity activity, Attempt attempt) {
        sender = new WeakReference<>(activity);
        senderOwner = attempt.owner;
        senderNumber = attempt.number;
        since = android.os.SystemClock.elapsedRealtime();
        paused = false;
    }

    public static synchronized void lifecycle(Activity activity, boolean resume) {
        if (sender == null || sender.get() != activity) return;
        long age = android.os.SystemClock.elapsedRealtime() - since;
        if (age < 0 || age > (paused ? 120000 : 10000)) { sender = null; return; }
        if (resume && paused) {
            record(Stage.sender_resumed,senderOwner,senderNumber);
            sender = null;
        } else if (!resume && !paused) {
            record(Stage.sender_paused,senderOwner,senderNumber);
            paused = true;
        }
    }

    // Fixed ring in host no-backup storage. No URI, recipient, raw exception,
    // user id, PID or package. Never wait for another process to release a lock.
    private static final int ROWS = 48, SLOT = 64;
    private static File journal(Context ctx) { return new File(ctx.getNoBackupFilesDir(),"share-checks-v1"); }

    static int cameraOwner() { return process; }
    static int cameraAttempt() { return 1 + (sequence.getAndIncrement() & 0x7fffffff) % 999999; }

    static void record(Stage stage,int owner,int attempt) {
        try (RandomAccessFile out = new RandomAccessFile(journal(BlackBoxCore.getContext()),"rw");
             FileLock lock = out.getChannel().tryLock()) {
            if (lock == null) return;
            int slot = out.length() == 0 ? 0 : out.readUnsignedByte() % ROWS;
            out.seek(1L + slot * SLOT);
            out.writeLong(System.currentTimeMillis());
            out.writeInt(owner);
            out.writeInt(attempt);
            out.writeUTF(stage.name());
            out.seek(0);
            out.writeByte((slot+1)%ROWS);
        } catch (Exception ignored) {}
    }

    public static String diagnostics(Context context) {
        long now = System.currentTimeMillis();
        StringBuilder result = new StringBuilder();
        java.text.SimpleDateFormat stamp = new java.text.SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",java.util.Locale.US);
        stamp.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        try (RandomAccessFile in = new RandomAccessFile(journal(context),"r");
             FileLock lock = in.getChannel().tryLock(0,Long.MAX_VALUE,true)) {
            if (lock == null) return "";
            int next = in.readUnsignedByte() % ROWS;
            for (int i = 0; i < ROWS; i++) {
                long offset = 1L + ((next+i)%ROWS)*SLOT;
                if (offset+18 > in.length()) continue;
                in.seek(offset);
                long time = in.readLong();
                int p = in.readInt(), attempt = in.readInt();
                if (time < now-86400000L || time > now || p < 0 || p > 999999 ||
                        attempt < 1 || attempt > 999999 || in.readUnsignedShort() > SLOT-18) continue;
                in.seek(offset+16);
                try {
                    Stage stage = Stage.valueOf(in.readUTF());
                    result.append(stamp.format(new java.util.Date(time))).append("  P")
                            .append(p).append(" A").append(attempt).append(" ").append(stage.name()).append('\n');
                } catch (IllegalArgumentException | java.io.IOException ignored) {}
            }
        } catch (Exception ignored) {}
        return result.toString();
    }
}
