package top.niunaijun.blackbox;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

/** Application window, scoped to the existing root. Never requests overlay permission or focus. */
final class SpaceBindPrompt {
    private PopupWindow popup;

    void show(Activity activity, String label, Runnable bind, Runnable dismiss) {
        View root = activity.getWindow().getDecorView();
        float scale = activity.getResources().getDisplayMetrics().density;
        int unit = Math.round(8 * scale);
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0xff25272e);
        background.setCornerRadius(3 * unit);
        bar.setBackground(background);
        TextView action = new TextView(activity);
        action.setText("绑定当前 Space\n" + label);
        action.setTextColor(0xffffffff);
        action.setTextSize(15);
        action.setMaxLines(2);
        action.setEllipsize(TextUtils.TruncateAt.END);
        action.setMaxWidth(Math.min(36 * unit, Math.max(12 * unit, root.getWidth() - 12 * unit)));
        action.setMinHeight(6 * unit);
        action.setGravity(Gravity.CENTER_VERTICAL);
        action.setPadding(2 * unit, unit, 0, unit);
        action.setFilterTouchesWhenObscured(true);
        action.setOnClickListener(v -> bind.run());
        bar.addView(action);
        TextView close = new TextView(activity);
        close.setText("×");
        close.setTextSize(24);
        close.setTextColor(0xffdedfe4);
        close.setContentDescription("暂不绑定");
        close.setGravity(Gravity.CENTER);
        close.setFilterTouchesWhenObscured(true);
        close.setOnClickListener(v -> dismiss.run());
        bar.addView(close, 6 * unit, 6 * unit);
        popup = new PopupWindow(bar, ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, false);
        popup.setOutsideTouchable(false);
        popup.setTouchModal(false);
        popup.setElevation(unit);
        popup.showAtLocation(root, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 14 * unit);
    }

    void close() {
        PopupWindow old = popup;
        popup = null;
        if (old != null) try { old.dismiss(); } catch (RuntimeException ignored) {}
    }
}
