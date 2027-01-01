package top.niunaijun.blackbox;

import android.app.Activity;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.view.View;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import java.util.function.BooleanSupplier;

/** UI for one challenged document resume, confined to the guest main thread (API 34+).
 * Neither the cover nor the Back callback can request a tab selection. */
final class SpaceEntrance {
    private final Activity activity;
    private final View decor;
    private final Handler handler;
    private final BooleanSupplier current;
    private final java.util.function.Consumer<TabProbe.Landing> leave;
    private final Runnable timeout = this::reveal;
    private final boolean observesInput;
    private Runnable backRetry;
    private OnBackInvokedCallback back;
    private TabProbe.Landing pending;
    // Available only after a previously armed root lost its row during warm-up.
    private TabProbe.Landing interruptedRow;
    private long tapUntil;
    private int tapRetries, tapLimit;
    private final Runnable retry = () -> afterTap(true);
    private OnBackInvokedDispatcher dispatcher;
    private TabProbe.Landing landing;
    private final long started = android.os.SystemClock.elapsedRealtime();
    // Optional, in-process and observation-only. Never give the host a Landing.
    java.util.function.BiConsumer<String, TabProbe.Landing> diagnostic;
    void observe(String phase, TabProbe.Landing proof) {
        try {
            if (diagnostic != null) diagnostic.accept(phase, proof);
        } catch (RuntimeException | LinkageError ignored) { }
    }

    private void mark(String phase) {
        observe(phase, landing);
        DualWatch.coldTime(phase, android.os.SystemClock.elapsedRealtime() - started);
    }
    private boolean closed;
    private Cover cover;

    // Drawable only: no window, focusable child, accessibility node or input receiver.
    private static final class Cover extends ColorDrawable implements View.OnLayoutChangeListener {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float x, y, unit;
        Cover() { super(0xff0d1017); }
        @Override public void onLayoutChange(View view, int l, int t, int r, int b,
                                              int ol, int ot, int or, int ob) {
            resize(view);
        }
        void resize(View view) {
            x = view.getWidth() / 2f;
            y = view.getHeight() / 2f;
            unit = view.getResources().getDisplayMetrics().density;
            setBounds(0, 0, view.getWidth(), view.getHeight());
        }
        @Override public void draw(Canvas canvas) {
            super.draw(canvas);
            paint.setColor(0xff706b98);
            canvas.drawCircle(x - 13 * unit, y, 3 * unit, paint);
            canvas.drawCircle(x + 13 * unit, y, 3 * unit, paint);
            paint.setColor(0xffc2bbff);
            canvas.drawCircle(x, y, 4 * unit, paint);
        }
    }

    SpaceEntrance(Activity activity, Handler handler, boolean observesInput, BooleanSupplier current, java.util.function.Consumer<TabProbe.Landing> leave) {
        this.observesInput = observesInput;
        this.activity = activity;
        this.handler = handler;
        this.current = current;
        this.leave = leave;
        decor = activity.getWindow().getDecorView();
    }

    static final long COVER_MS = 3200L;
    private long deadline;
    private Runnable frame;
    private android.view.ViewTreeObserver frameTree;

    // One absolute budget per guarded entry, even if the callback is replaced
    // or a matching parked tab subsequently rolls back to the Chat row.
    void showUntil(long end) {
        if (deadline != 0L) return;
        deadline = end;
        coverPending();
    }

    void coverPending() {
        long remaining = deadline - android.os.SystemClock.elapsedRealtime();
        if (cover != null || remaining <= 0 || remaining > COVER_MS) return;
        try {
            if (closed || activity.isInMultiWindowMode() || activity.isInPictureInPictureMode()) return;
            cover = new Cover();
            cover.resize(decor);
            decor.addOnLayoutChangeListener(cover);
            decor.getOverlay().add(cover);
            if (!handler.postDelayed(timeout, remaining)) reveal();
        } catch (RuntimeException | LinkageError ignored) { reveal(); }
    }

    boolean covered() { return cover != null; }

    // The visual budget must not extend callback replacement, BEGIN or
    // early sampling eligibility past the original 1.6 s guard window.
    boolean withinEntryWindow() {
        return covered() && android.os.SystemClock.elapsedRealtime() < deadline - COVER_MS + 1600L;
    }

    // Compose may expose the selected node before painting its content.
    // Keep the opaque drawable for one submitted frame. A stalled renderer
    // must never trap the user, even if its callback arrives after a pause.
    private void afterSelectionFrame() {
        if (cover == null || closed || frame != null) return;
        try {
            frame = new Runnable() {
                @Override public void run() {
                    if (frame == this) reveal();
                }
            };
            if (!handler.postDelayed(frame, 100L)) { reveal(); return; }
            if (decor.isHardwareAccelerated()) {
                frameTree = decor.getViewTreeObserver();
                frameTree.registerFrameCommitCallback(frame);
                decor.invalidate();
            }
        } catch (RuntimeException | LinkageError ignored) { reveal(); }
    }

    void reveal() {
        Runnable pendingFrame = frame;
        frame = null;
        if (pendingFrame != null) {
            handler.removeCallbacks(pendingFrame);
            try {
                if (frameTree != null && frameTree.isAlive())
                    frameTree.unregisterFrameCommitCallback(pendingFrame);
            } catch (RuntimeException | LinkageError ignored) { }
            frameTree = null;
        }
        Cover old = cover;
        if (old == null) return;
        cover = null;
        mark("entry_revealed");
        handler.removeCallbacks(timeout);
        try { decor.removeOnLayoutChangeListener(old); }
        catch (RuntimeException | LinkageError ignored) { }
        try { decor.getOverlay().remove(old); }
        catch (RuntimeException | LinkageError ignored) { }
    }

    boolean armed() { return !closed && dispatcher != null; }

    void selected(TabProbe.Landing proof, boolean restored) {
        selected(proof, restored, Reveal.NOW);
    }

    enum Reveal { NOW, AFTER_FRAME, AFTER_STABLE }

    void selected(TabProbe.Landing proof, boolean restored, Reveal when) {
        if (when == Reveal.AFTER_FRAME) afterSelectionFrame();
        else if (when == Reveal.NOW) reveal();
        if (closed || proof == null || dispatcher != null) return;
        try {
            if (!current.getAsBoolean()) return;
            interruptedRow = null;
            landing = proof;
            back = new android.window.OnBackAnimationCallback() {
                @Override public void onBackStarted(android.window.BackEvent ignored) {
                    if (back == this) {
                        cancelBackRetry();
                        NotificationChecks.client(Client.back_system_started);
                        observe("back_system_started", null);
                    }
                }
                @Override public void onBackCancelled() {
                    if (back == this) {
                        cancelBackRetry();
                        NotificationChecks.client(Client.back_system_cancelled);
                        observe("back_system_cancelled", null);
                    }
                }
                @Override public void onBackInvoked() {
                    if (back == this) park(true);
                }
            };
            dispatcher = activity.getOnBackInvokedDispatcher();
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
            NotificationChecks.client(Client.back_attached);
            mark(restored ? "back_restored" : "back_selected");
        } catch (RuntimeException | LinkageError ignored) { close(Client.back_drop_install); }
    }

    void close(Client reason) {
        closed = true;
        reveal();
        clearLanding(reason);
    }

    // Keep no action authority across a disappearing or deselected row.
    void clearLanding(Client reason) {
        interruptedRow = (reason == Client.back_drop_row || reason == Client.back_drop_idle)
                && armed() ? landing : null;
        cancelBackRetry();
        handler.removeCallbacks(retry);
        pending = landing = null;
        OnBackInvokedCallback prior = back;
        back = null;
        OnBackInvokedDispatcher old = dispatcher;
        dispatcher = null;
        if (old != null) {
            mark("back_disarmed");
            observe(reason.name(), null);
            NotificationChecks.client(reason);
            try { old.unregisterOnBackInvokedCallback(prior); }
            catch (RuntimeException | LinkageError ignored) {
                NotificationChecks.client(Client.back_unregister_failed);
            }
        }
    }

    // DOWN on the cover must stop selection, but can precede Android's Back
    // dispatch. Retain the same callback. If the tab row briefly vanished,
    // allow one fresh, exact root check before restoring Back only.
    void dismissCover() {
        reveal();
        if (armed()) {
            NotificationChecks.client(Client.back_cover_kept);
            return;
        }
        TabProbe.Landing proof = interruptedRow;
        interruptedRow = null;
        if (proof != null && !closed) {
            try {
                if (keyboardHidden() && proof.inspect(activity, decor, current, false)
                        == TabProbe.Landing.Result.SAME && current.getAsBoolean()) {
                    selected(proof, true);
                    if (armed()) {
                        NotificationChecks.client(Client.back_cover_restored);
                        return;
                    }
                }
            } catch (Exception | LinkageError ignored) { }
            NotificationChecks.client(Client.back_cover_unconfirmed);
        }
        close(Client.back_drop_cover);
    }

    // Retain only the original root fingerprint. Never keep selection authority.
    TabProbe.Landing snapshot() { return closed ? null : pending != null ? pending : landing; }
    // On very fast follow-up input, validate immediately instead of permanently
    // dropping the handler. The original gesture still goes through the normal checks.
    void beforeDown() {
        cancelBackRetry();
        if (pending == null) return;
        handler.removeCallbacks(retry);
        afterTap(false);
    }

    boolean checkingTap() { return pending != null; }

    boolean suspendTap(boolean direction) {
        if (!armed()) return false;
        TabProbe.Landing proof = landing;
        clearLanding(Client.back_drop_tap);
        pending = proof;
        // An ambiguous drag is still forwarded. Only re-arm after a fresh
        // exact match; never replay the drag or navigate on its behalf.
        tapUntil = android.os.SystemClock.elapsedRealtime() + (direction ? 700L : 500L);
        tapLimit = direction ? 4 : 2;
        tapRetries = 0;
        return handler.postDelayed(retry, 150L);
    }

    boolean keyboardHidden() {
        android.view.WindowInsets insets = decor.getRootWindowInsets();
        return insets != null && !insets.isVisible(android.view.WindowInsets.Type.ime());
    }

    // A redraw can briefly remove the row or its page. Stay disarmed while
    // loading. A new DOWN ends the wait, and a deselected tab is final.
    private void afterTap(boolean mayWait) {
        TabProbe.Landing proof = pending;
        if (closed || proof == null) return;
        try {
            if (current.getAsBoolean() && keyboardHidden() &&
                    android.os.SystemClock.elapsedRealtime() <= tapUntil) {
                TabProbe.Landing.Result state = proof.inspect(activity, decor, current, false);
                if (closed || pending != proof) return;
                long remaining = tapUntil - android.os.SystemClock.elapsedRealtime();
                if (remaining >= 0 && current.getAsBoolean() && keyboardHidden()) {
                    if (state == TabProbe.Landing.Result.SAME) {
                        pending = null;
                        selected(proof, true);
                        if (armed()) {
                            NotificationChecks.client(Client.back_tap_restored);
                            return;
                        }
                    } else if (state == TabProbe.Landing.Result.LOADING && mayWait &&
                            remaining >= 100L && tapRetries < tapLimit && handler.postDelayed(retry, 100L)) {
                        tapRetries++;
                        NotificationChecks.client(Client.back_tap_loading);
                        return;
                    }
                }
            }
        } catch (Exception | LinkageError ignored) { }
        observe("back_tap_mismatch", proof);
        NotificationChecks.client(Client.back_tap_mismatch);
        close(Client.back_drop_tap);
        leave.accept(null);
    }

    boolean unclaimedEdge() {
        if (!armed()) return false;
        android.view.WindowInsets insets = decor.getRootWindowInsets();
        if (insets == null || insets.isVisible(android.view.WindowInsets.Type.ime())) return false;
        return park(false);
    }

    private void cancelBackRetry() {
        if (backRetry == null) return;
        handler.removeCallbacks(backRetry);
        NotificationChecks.client(Client.back_retry_cancelled);
        backRetry = null;
    }

    // Keep the original proof and deadline. A later gesture, focus loss,
    // pause or detach invalidates pending work. A passive observer cannot
    // see new touches, so it must never schedule a delayed navigation.
    private static final int[] BACK_DELAYS = {48, 80, 112, 128};

    private boolean park(boolean systemBack) {
        if (backRetry != null) return true;
        return park(systemBack, 0, android.os.SystemClock.elapsedRealtime() + 450L);
    }

    private boolean recheckBack(TabProbe.Landing proof, boolean systemBack, int attempt, long until) {
        if (!observesInput || attempt >= BACK_DELAYS.length) return false;
        int delay = BACK_DELAYS[attempt];
        long due = android.os.SystemClock.elapsedRealtime() + delay;
        if (due > until) return false;
        backRetry = new Runnable() {
            @Override public void run() {
                if (backRetry != this) return;
                backRetry = null;
                try {
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now <= until && now <= due + 72L && armed() && landing == proof &&
                            current.getAsBoolean() && proof.token == decor.getWindowToken() &&
                            activity.hasWindowFocus() && decor.hasWindowFocus() &&
                            keyboardHidden() && activity.isTaskRoot() &&
                            !activity.isInMultiWindowMode() && !activity.isInPictureInPictureMode()) {
                        park(systemBack, attempt + 1, until);
                        return;
                    }
                } catch (RuntimeException | LinkageError ignored) { }
                NotificationChecks.client(Client.back_retry_cancelled);
            }
        };
        if (handler.postDelayed(backRetry, delay)) {
            NotificationChecks.client(Client.back_retry_loading);
            if (attempt == 0) observe("back_load_wait", null);
            return true;
        }
        backRetry = null;
        return false;
    }

    @SuppressWarnings("deprecation")
    private boolean park(boolean systemBack, int attempt, long until) {
        boolean retrying = attempt != 0;
        if (!armed()) return false;
        if (!retrying) NotificationChecks.client(systemBack ? Client.back_system_invoked : Client.back_edge_attempt);
        observe(retrying ? "back_retry" : systemBack ? "back_system_invoked" : "back_edge_attempt", null);
        TabProbe.Landing proof = landing;
        boolean parked = false;
        Client outcome = Client.back_changed;
        try {
            if (current.getAsBoolean() && keyboardHidden()) {
                TabProbe.Landing.Result state = proof.inspect(activity, decor, current, false);
                if (armed() && landing == proof && current.getAsBoolean()) {
                    if (!keyboardHidden() || android.os.SystemClock.elapsedRealtime() > until) {
                        observe("back_load_cancelled", null);
                        return true;
                    }
                    if (state == TabProbe.Landing.Result.LOADING) {
                        if (!recheckBack(proof, systemBack, attempt, until)) {
                            observe("back_load_unresolved", null);
                            close(Client.back_drop_completed);
                            leave.accept(null);
                        }
                        // Own the committed gesture, including edge UP. Never
                        // deliver it to a screen that appeared during loading.
                        return true;
                    }
                    if (state == TabProbe.Landing.Result.SAME) {
                        // A verified root owns this gesture even if Android refuses
                        // to park. Do not pop Muse's history or send a second Back.
                        try {
                            parked = activity.moveTaskToBack(false);
                        } catch (RuntimeException | LinkageError denied) {
                            observe("back_park_error", null);
                        }
                        outcome = parked ? Client.back_parked : Client.back_refused;
                    }
                }
            }
        } catch (Exception | LinkageError ignored) { /* No task move without proof. */ }
        mark(outcome.name());
        NotificationChecks.client(outcome);
        // Return value means consumed for edge UP. Keep the existing guard
        // on refusal; no automatic retry, and each new gesture rechecks proof.
        if (outcome == Client.back_refused) return true;
        close(Client.back_drop_completed);
        leave.accept(parked ? proof : null);
        // Only a synchronous mismatch can be handed back to Muse.
        if (!retrying && !parked && systemBack && !activity.isDestroyed() && !activity.isFinishing())
            activity.onBackPressed();
        return parked || retrying;
    }
}
