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
    private OnBackInvokedCallback back;
    private TabProbe.Landing pending;
    private final Runnable retry = this::afterTap;
    private OnBackInvokedDispatcher dispatcher;
    private TabProbe.Landing landing;
    private final long started = android.os.SystemClock.elapsedRealtime();
    private void mark(String phase) {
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

    SpaceEntrance(Activity activity, Handler handler, BooleanSupplier current, java.util.function.Consumer<TabProbe.Landing> leave) {
        this.activity = activity;
        this.handler = handler;
        this.current = current;
        this.leave = leave;
        decor = activity.getWindow().getDecorView();
    }

    void show() { show(1600L); }

    void show(long remaining) {
        if (remaining <= 0 || remaining > 1600L) return;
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

    void reveal() {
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
        reveal();
        if (closed || proof == null || dispatcher != null) return;
        try {
            if (!current.getAsBoolean()) return;
            landing = proof;
            back = new android.window.OnBackAnimationCallback() {
                @Override public void onBackStarted(android.window.BackEvent ignored) {
                    if (back == this) NotificationChecks.client(Client.back_system_started);
                }
                @Override public void onBackCancelled() {
                    if (back == this) NotificationChecks.client(Client.back_system_cancelled);
                }
                @Override public void onBackInvoked() {
                    if (back == this) park(true);
                }
            };
            dispatcher = activity.getOnBackInvokedDispatcher();
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
            NotificationChecks.client(Client.back_attached);
            mark(restored ? "back_restored" : "back_selected");
        } catch (RuntimeException | LinkageError ignored) { close(); }
    }

    void close() {
        closed = true;
        reveal();
        clearLanding();
    }

    // Keep the input guard but drop the Back handler for the vanished root.
    void clearLanding() {
        handler.removeCallbacks(retry);
        pending = landing = null;
        OnBackInvokedCallback prior = back;
        back = null;
        OnBackInvokedDispatcher old = dispatcher;
        dispatcher = null;
        if (old != null) mark("back_disarmed");
        if (old != null) try { old.unregisterOnBackInvokedCallback(prior); }
        catch (RuntimeException | LinkageError ignored) { }
    }

    // Retain only the original root fingerprint. Never keep selection authority.
    TabProbe.Landing snapshot() { return closed ? null : pending != null ? pending : landing; }
    // On very fast follow-up input, validate immediately instead of permanently
    // dropping the handler. The original gesture still goes through the normal checks.
    void beforeDown() {
        if (pending == null) return;
        handler.removeCallbacks(retry);
        afterTap();
    }

    boolean checkingTap() { return pending != null; }

    boolean suspendTap() {
        if (!armed()) return false;
        TabProbe.Landing proof = landing;
        clearLanding();
        pending = proof;
        return handler.postDelayed(retry, 150L);
    }

    private boolean keyboardHidden() {
        android.view.WindowInsets insets = decor.getRootWindowInsets();
        return insets != null && !insets.isVisible(android.view.WindowInsets.Type.ime());
    }

    private void afterTap() {
        TabProbe.Landing proof = pending;
        if (closed || proof == null) return;
        try {
            if (current.getAsBoolean() && keyboardHidden() && proof.matches(activity, decor, current) &&
                    pending == proof && current.getAsBoolean()) {
                pending = null;
                selected(proof, true);
                if (armed()) {
                    NotificationChecks.client(Client.back_tap_restored);
                    return;
                }
            }
        } catch (Exception | LinkageError ignored) { }
        NotificationChecks.client(Client.back_tap_mismatch);
        close();
        leave.accept(null);
    }

    boolean unclaimedEdge() {
        if (!armed()) return false;
        android.view.WindowInsets insets = decor.getRootWindowInsets();
        if (insets == null || insets.isVisible(android.view.WindowInsets.Type.ime())) return false;
        return park(false);
    }

    @SuppressWarnings("deprecation")
    private boolean park(boolean systemBack) {
        if (!armed()) return false;
        NotificationChecks.client(systemBack ? Client.back_system_invoked : Client.back_edge_attempt);
        TabProbe.Landing proof = landing;
        boolean parked = false;
        Client outcome = Client.back_changed;
        try {
            if (current.getAsBoolean() && keyboardHidden() && proof.matches(activity, decor, current) &&
                    armed() && landing == proof && current.getAsBoolean()) {
                parked = activity.moveTaskToBack(false);
                outcome = parked ? Client.back_parked : Client.back_refused;
            }
        } catch (Exception | LinkageError ignored) { /* Let Muse handle this Back below. */ }
        mark(outcome.name());
        NotificationChecks.client(outcome);
        close();
        leave.accept(parked ? proof : null);
        if (!parked && systemBack && !activity.isDestroyed() && !activity.isFinishing()) activity.onBackPressed();
        return parked;
    }
}
