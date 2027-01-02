package io.github.chromix.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** Content-sized sheet following Chrome's NTP customization layout and theme. */
final class ScriptPanelLayout extends LinearLayout {
    final ScrollView scroll;
    final LinearLayout content;

    ScriptPanelLayout(Context context) {
        super(context);
        setOrientation(VERTICAL);
        GradientDrawable background = NativeUi.shape(context, NativeUi.panelSurface(context), 0);
        float radius = dp(28);
        background.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        setBackground(background);
        setClipToOutline(true);
        scroll = new ScrollView(context);
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        scroll.setClipToPadding(false);
        addView(scroll, new LayoutParams(-1, -2));
        content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        // One shared inset keeps panel titles, site labels and script rows aligned.
        content.setPaddingRelative(dp(24), 0, dp(24), dp(16));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override protected void onMeasure(int width, int height) {
        if (MeasureSpec.getSize(width) > dp(640)) {
            width = MeasureSpec.makeMeasureSpec(dp(640), MeasureSpec.EXACTLY);
        }
        int limit = (int) (getResources().getDisplayMetrics().heightPixels * .85f);
        if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED) limit = Math.min(limit, MeasureSpec.getSize(height));
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
    }

    boolean show(Activity activity, Dialog dialog) {
        BottomSheet.addHandle(this, dialog);
        return BottomSheet.show(activity, dialog, this);
    }
}
