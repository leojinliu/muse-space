package top.niunaijun.blackbox;

import android.app.Activity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.WindowInsets;
import top.niunaijun.blackbox.core.system.notification.NotificationChecks.Client;
import android.view.ViewConfiguration;

/**
 * Keep an existing root Back handler across a one-finger vertical scroll.
 * Never consumes input or grants navigation. Android applies touch slop.
 * Keep no MotionEvent, coordinates or view after the gesture.
 */
final class SpaceScroll extends GestureDetector.SimpleOnGestureListener {
    private GestureDetector detector;
    private boolean vertical, rejected, leftEdge, rightward;
    private float travelX, travelY, netRight;
    private boolean inGestureStrip, complete;
    private int threshold, slop;
    private boolean recovered;
    boolean recoveredFlick() { return recovered; }
    private float originX, originY;
    private Client outcome;

    Client outcome() { return outcome; }
    boolean completedEdge() { return complete; }

    // Only use the left system gesture area of this window. Exclude the
    // navigation bar, keyboards, multi-window and non-touch input.
    private boolean systemEdge(Activity a, MotionEvent down) {
        if (a == null || down.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER ||
                a.isInMultiWindowMode() || a.isInPictureInPictureMode()) return false;
        android.view.View decor = a.getWindow().getDecorView();
        WindowInsets insets = decor.getRootWindowInsets();
        if (insets == null || insets.isVisible(WindowInsets.Type.ime())) return false;
        android.graphics.Insets strip = insets.getInsets(WindowInsets.Type.systemGestures());
        slop = ViewConfiguration.get(a).getScaledTouchSlop();
        threshold = Math.max(6 * slop,
                Math.round(64 * decor.getResources().getDisplayMetrics().density));
        return strip.left > 0 && down.getX() >= 0 && down.getX() < Math.min(strip.left, threshold / 2) &&
                down.getY() > strip.top && down.getY() < decor.getHeight() - strip.bottom;
    }

    @Override public boolean onDown(MotionEvent event) {
        leftEdge = inGestureStrip || (event.getEdgeFlags() & MotionEvent.EDGE_LEFT) != 0;
        return true;
    }

    @Override public boolean onScroll(MotionEvent first, MotionEvent next, float dx, float dy) {
        if (!vertical && !rightward) {
            if (first == null || next.getEventTime() - first.getEventTime() >=
                    ViewConfiguration.getLongPressTimeout()) rejected = true;
            if (Math.abs(dy) > Math.abs(dx)) vertical = true;
            else if (leftEdge && dx < 0) rightward = true;
            else rejected = true;
        }
        // A short sideways sample at the end of a vertical scroll used to
        // disable Back until the next launch. Reject a real change of axis.
        netRight -= dx;
        travelX += Math.abs(dx);
        travelY += Math.abs(dy);
        if ((vertical && travelX >= travelY) || (rightward && (netRight <= 0 || travelY >= travelX)))
            rejected = true;
        return false;
    }

    // Android cancels claimed gestures before dispatching Back. An UP can
    // qualify only for a completed, fast single-finger drag inside the system strip.
    boolean keep(Activity owner, MotionEvent e) {
        complete = recovered = false;
        outcome = null;
        try {
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_CANCEL) {
                if (inGestureStrip) outcome = Client.back_edge_cancel;
                reset();
                return true;
            }
            if (action == MotionEvent.ACTION_DOWN && detector == null) {
                inGestureStrip = systemEdge(owner,e);
                if (inGestureStrip) {
                    originX = e.getX();
                    originY = e.getY();
                }
                detector = new GestureDetector(owner, this);
                detector.setOnDoubleTapListener(null);
                detector.setIsLongpressEnabled(false);
            } else if (detector == null || (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP)) {
                outcome = Client.back_yield_pointer;
                reset();
                return false;
            }
            if (e.getPointerCount() != 1) {
                outcome = Client.back_yield_pointer;
                reset();
                return false;
            }
            detector.onTouchEvent(e);
            if (action != MotionEvent.ACTION_UP) return true;
            boolean edge = !rejected && rightward && netRight >= 2 * travelY && netRight >= 0.8f * travelX;
            // A quick flick can deliver DOWN and UP without a MOVE. Check
            // the actual endpoint too, so a last-moment reversal cannot park.
            if (inGestureStrip) {
                float x = e.getX() - originX;
                float y = Math.abs(e.getY() - originY);
                edge = !rejected && !vertical && (edge || travelX == 0) &&
                        x > 0 && x >= 2 * y && x >= 0.8f * travelX;
                long duration = e.getEventTime() - e.getDownTime();
                // The detector may lock onto a slightly diagonal first MOVE
                // and omit the long final segment delivered only with UP.
                // Include that segment when bounding reverse and vertical travel.
                float reverse = (travelX - netRight) / 2f + Math.max(0f, netRight - x);
                recovered = !edge && duration > 0 && duration <= 220L &&
                        duration < ViewConfiguration.getLongPressTimeout() &&
                        x >= threshold && x >= 3f * y && travelY <= 2f * slop &&
                        reverse <= slop && x >= 3f * travelY;
                edge |= recovered;
                complete = edge && x >= threshold && duration > 0 &&
                        duration < ViewConfiguration.getLongPressTimeout();
            }
            boolean keep = edge || (!rejected && vertical);
            if (edge) {
                outcome = complete ? Client.back_edge_unclaimed : Client.back_edge_kept;
            } else if (!keep) {
                outcome = travelX == 0 && travelY == 0 ? Client.back_yield_tap : Client.back_yield_direction;
            }
            reset();
            return keep;
        } catch (RuntimeException | LinkageError ignored) {
            outcome = Client.back_yield_error;
            reset();
            return false;
        }
    }

    void reset() {
        detector = null;
        vertical = rejected = leftEdge = rightward = false;
        originX = originY = 0;
        inGestureStrip = false;
        netRight = travelX = travelY = 0;
    }
}
