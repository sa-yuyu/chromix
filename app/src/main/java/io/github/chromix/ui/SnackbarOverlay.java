package io.github.chromix.ui;

import static io.github.chromix.ui.NativeUi.*;

import io.github.chromix.R;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.FrameLayout;

final class SnackbarOverlay {
    private SnackbarOverlay() { }

    /** Non-blocking M3 Snackbar overlay with optional action button; falls back to Toast if unattached. */
    static void show(View anchor, String message, String actionLabel, Runnable action) {
        show(anchor, message, actionLabel, action, null);
    }

    static void show(View anchor, String message, String actionLabel, Runnable action, Runnable onDismiss) {
        if (onDismiss != null && (anchor == null || !anchor.isAttachedToWindow())) { onDismiss.run(); return; }
        if (anchor == null) return;
        Context context = settingsContext(anchor.getContext());
        android.view.ViewGroup host = findSnackbarHost(anchor);
        if (host == null) {
            if (onDismiss != null) onDismiss.run();
            android.widget.Toast.makeText(anchor.getContext(), message, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        View existing = host.findViewWithTag("chromix_snackbar");
        if (existing != null) host.removeView(existing);

        int bg = inverseSurface(context);
        int fg = inverseOnSurface(context);
        int actColor = inversePrimary(context);

        android.widget.LinearLayout bar = new android.widget.LinearLayout(context);
        bar.setTag("chromix_snackbar");
        bar.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(shape(context, bg, 12));
        bar.setElevation(dp(context, 6));
        bar.setPaddingRelative(dp(context, 16), dp(context, 8),
                dp(context, actionLabel != null ? 8 : 16), dp(context, 8));
        bar.setMinimumHeight(dp(context, UiMetrics.CONTROL_HEIGHT));

        android.widget.TextView text = new android.widget.TextView(context);
        text.setText(message);
        text.setTextSize(UiMetrics.BODY);
        text.setTextColor(fg);
        text.setMaxLines(2);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(text, new android.widget.LinearLayout.LayoutParams(0, -2, 1));

        Runnable dismiss = () -> {
            if (bar.getParent() == host) {
                if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    bar.animate().alpha(0f).translationY(dp(context, 12)).setDuration(150)
                            .withEndAction(() -> { if (bar.getParent() == host) host.removeView(bar); })
                            .start();
                } else {
                    host.removeView(bar);
                }
            }
        };

        boolean[] accepted = {false};
        if (actionLabel != null && !actionLabel.isEmpty() && action != null) {
            Button act = new Button(context, null, android.R.attr.borderlessButtonStyle);
            act.setText(actionLabel);
            act.setAllCaps(false);
            act.setTextSize(UiMetrics.BODY);
            act.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            act.setTextColor(actColor);
            act.setMinWidth(0); act.setMinimumWidth(0);
            act.setMinHeight(dp(context, UiMetrics.CONTROL_HEIGHT)); act.setMinimumHeight(dp(context, UiMetrics.CONTROL_HEIGHT));
            act.setPaddingRelative(dp(context, 12), 0, dp(context, 12), 0);
            act.setBackground(new RippleDrawable(ColorStateList.valueOf((actColor & 0xffffff) | 0x24000000),
                    null, shape(context, Color.WHITE, 20)));
            act.setOnClickListener(v -> {
                accepted[0] = true;
                bar.removeCallbacks(dismiss);
                if (bar.getParent() == host) host.removeView(bar);
                action.run();
            });
            bar.addView(act, new android.widget.LinearLayout.LayoutParams(-2, -2));
        }

        int bottomInset = 0;
        android.view.WindowInsets rootInsets = host.getRootWindowInsets();
        if (rootInsets != null) {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                bottomInset = rootInsets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.ime()).bottom;
            } else {
                @SuppressWarnings("deprecation")
                int legacyBottom = rootInsets.getSystemWindowInsetBottom();
                bottomInset = legacyBottom;
            }
        }
        int maxWidth = Math.min(context.getResources().getDisplayMetrics().widthPixels - dp(context, 32), dp(context, 560));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(maxWidth, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = bottomInset + dp(context, 16);
        host.addView(bar, lp);
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            bar.setAlpha(0f);
            bar.setTranslationY(dp(context, 16));
            bar.animate().alpha(1f).translationY(0f).setDuration(180).start();
        }
        bar.postDelayed(dismiss, 3400);
        bar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                bar.removeCallbacks(dismiss);
                if (!accepted[0] && onDismiss != null) onDismiss.run();
            }
        });
    }

    private static android.view.ViewGroup findSnackbarHost(View anchor) {
        View root = anchor.getRootView();
        if (root != null) {
            View content = root.findViewById(android.R.id.content);
            if (content instanceof FrameLayout fl) return fl;
            if (root instanceof FrameLayout fl) return fl;
        }
        View current = anchor;
        FrameLayout last = null;
        while (current != null) {
            if (current instanceof FrameLayout fl) last = fl;
            current = current.getParent() instanceof View parent ? parent : null;
        }
        return last;
    }
}
