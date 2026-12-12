// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.ui.NativeUi.dp;

import android.content.Context;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

/** A short list of actions anchored to the invoking control. */
final class AnchoredMenu implements View.OnAttachStateChangeListener {
    private final View anchor;
    private final LinearLayout rows;
    private final PopupWindow popup;
    private int preferredWidth;

    AnchoredMenu(View anchor) {
        this.anchor = anchor;
        Context context = anchor.getContext();
        rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        int inset = dp(context, 4);
        rows.setPadding(0, inset, 0, inset);
        ScrollView scroll = new ScrollView(context);
        scroll.addView(rows, new ScrollView.LayoutParams(-1, -2));
        popup = new PopupWindow(scroll, -2, -2, true);
        popup.setBackgroundDrawable(NativeUi.shape(context, NativeUi.groupSurface(context), UiMetrics.MENU_RADIUS));
        popup.setElevation(dp(context, UiMetrics.MENU_ELEVATION));
        popup.setOutsideTouchable(true);
        popup.setOnDismissListener(() -> anchor.removeOnAttachStateChangeListener(this));
    }

    void add(String glyph, CharSequence title, boolean destructive, Runnable action) {
        Context context = anchor.getContext();
        TextView item = new TextView(context);
        int color = destructive ? NativeUi.error(context) : NativeUi.color(context, android.R.attr.textColorPrimary);
        item.setText(title);
        item.setTextSize(UiMetrics.BODY);
        item.setTextColor(color);
        item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        item.setMinHeight(dp(context, UiMetrics.CONTROL_HEIGHT));
        int side = dp(context, UiMetrics.ROW_HORIZONTAL);
        item.setPaddingRelative(side, dp(context, 8), side, dp(context, 8));
        ChromeUiIcon icon = new ChromeUiIcon(context, glyph);
        int size = dp(context, UiMetrics.MENU_ICON);
        icon.setBounds(0, 0, size, size);
        icon.setTint(color);
        item.setCompoundDrawablesRelative(icon, null, null, null);
        int gap = dp(context, 12);
        item.setCompoundDrawablePadding(gap);
        // Relative drawables may not be resolved until the popup attaches to the window.
        int textWidth = (int) Math.ceil(android.text.Layout.getDesiredWidth(title, item.getPaint()));
        preferredWidth = Math.max(preferredWidth, side * 2 + size + gap + textWidth);
        NativeUi.selectable(item, UiMetrics.MENU_RADIUS);
        item.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        rows.addView(item, new LinearLayout.LayoutParams(-1, -2));
    }

    void show() {
        if (!anchor.isShown() || !anchor.isAttachedToWindow() || rows.getChildCount() == 0) return;
        Rect frame = new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        int width = Math.min(preferredWidth, Math.min(dp(anchor.getContext(), 280),
                frame.width() - dp(anchor.getContext(), 32)));
        int height = popup.getMaxAvailableHeight(anchor);
        if (width <= 0 || height <= 0) return;
        rows.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        popup.setWidth(rows.getMeasuredWidth());
        popup.setHeight(Math.min(height, rows.getMeasuredHeight()));
        anchor.addOnAttachStateChangeListener(this);
        popup.showAsDropDown(anchor, 0, 0, Gravity.END);
    }

    @Override public void onViewAttachedToWindow(View view) { }
    @Override public void onViewDetachedFromWindow(View view) { popup.dismiss(); }
}
