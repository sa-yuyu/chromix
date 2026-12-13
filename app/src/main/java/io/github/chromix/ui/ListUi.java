package io.github.chromix.ui;

import static io.github.chromix.ui.NativeUi.dp;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.LinearLayout.LayoutParams;
import android.widget.ListView;
import android.widget.TextView;

/** Shared controls for searchable settings pages. */
final class ListUi {
    private ListUi() {}

    static EditText search(LinearLayout parent, NativeUi material, String hint, String query) {
        return search(parent, material.inputNoAutofill(parent.getContext()), hint, query);
    }

    static <T extends TextView> T search(LinearLayout parent, T search, String hint, String query) {
        Context context = parent.getContext();
        boolean inline = parent.getOrientation() == LinearLayout.HORIZONTAL;
        search.setHint(hint);
        search.setSingleLine(true);
        search.setTextSize(inline ? UiMetrics.INPUT : UiMetrics.ROW_TITLE);
        search.setMinHeight(dp(context, UiMetrics.CONTROL_HEIGHT));
        search.setPadding(dp(context, inline ? 20 : 18), dp(context, 10), dp(context, 16), dp(context, 10));
        search.setBackgroundTintList(null);
        search.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), inline ? 28 : 24));
        LayoutParams params = inline ? new LayoutParams(0, -2, 1) : new LayoutParams(-1, -2);
        params.topMargin = dp(context, 8);
        if (inline) params.bottomMargin = dp(context, 5);
        parent.addView(search, params);
        search.setText(query);
        return search;
    }

    static LinearLayout filters(LinearLayout parent, int top, int bottom) {
        Context context = parent.getContext();
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        LayoutParams params = parent.getOrientation() == LinearLayout.HORIZONTAL
                ? new LayoutParams(0, -2, 1) : new LayoutParams(-1, -2);
        params.topMargin = dp(context, top);
        params.bottomMargin = dp(context, bottom);
        parent.addView(scroll, params);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        scroll.addView(row, new ViewGroup.LayoutParams(-2, -2));
        return row;
    }

    static Button chip(LinearLayout row, NativeUi material) {
        Button chip = material.button(row.getContext(), false);
        LayoutParams params = new LayoutParams(-2, -2);
        if (row.getChildCount() > 0) params.setMarginStart(dp(row.getContext(), UiMetrics.CHIP_GAP));
        row.addView(chip, params);
        return chip;
    }

    static ListView list(Context context) {
        ListView list = new ListView(context);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        list.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        list.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        return list;
    }

    static TextView label(Context context, int size, boolean primary) {
        TextView view = new TextView(context);
        view.setTextSize(size);
        view.setTextColor(NativeUi.color(context, primary ? android.R.attr.textColorPrimary : android.R.attr.textColorSecondary));
        return view;
    }

    static TextView empty(LinearLayout parent) {
        TextView empty = label(parent.getContext(), UiMetrics.BODY, false);
        empty.setGravity(Gravity.CENTER);
        emptyIcon(empty, Icon.SEARCH);
        parent.addView(empty, new LayoutParams(-1, 0, 1));
        return empty;
    }

    static void emptyIcon(TextView text, Icon glyph) {
        if (glyph.equals(text.getTag())) return;
        text.setTag(glyph);
        Context ctx = text.getContext();
        ChromeUiIcon icon = new ChromeUiIcon(ctx, glyph);
        icon.setTint(text.getCurrentTextColor());
        int size = dp(ctx, 32);
        icon.setBounds(0, 0, size, size);
        text.setCompoundDrawablesRelative(null, icon, null, null);
        text.setCompoundDrawablePadding(dp(ctx, 12));
    }

    static void reveal(View view, boolean visible) {
        view.animate().cancel();
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
        view.setAlpha(1f);
        if (visible && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            view.setAlpha(0f);
            view.animate().alpha(1f).setDuration(150).start();
        }
    }

    static Button smallAction(NativeUi material, LinearLayout parent, String text, Runnable action) {
        Button button = material.compactOutlinedButton(parent.getContext());
        button.setText(text);
        button.setTextSize(UiMetrics.CAPTION);
        button.setFocusable(false);
        button.setOnClickListener(v -> action.run());
        LayoutParams params = new LayoutParams(-2, -2);
        params.setMarginEnd(dp(parent.getContext(), 8));
        parent.addView(button, params);
        return button;
    }
}
