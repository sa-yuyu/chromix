// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

final class EditorControls {
    private final Activity activity;

    EditorControls(Activity activity) {
        this.activity = activity;
    }

    enum EditorIcon { BACK, UNDO, REDO, SEARCH, WRAP, JUMP, PREV, NEXT }

    Button toolbarButton(EditorIcon iconName, String desc, int color, Runnable action) {
        Button b = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        b.setText("");
        b.setContentDescription(desc);
        b.setTooltipText(desc);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((color & 0xffffff) | 0x20000000),
                null, roundRect(0xFFFFFFFF, 24)));
        b.setForeground(new EditorIconDrawable(iconName, color, dp(22)));
        b.setForegroundGravity(Gravity.CENTER);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private static final class EditorIconDrawable extends android.graphics.drawable.Drawable {
        private final EditorIcon name;
        private final int size;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        EditorIconDrawable(EditorIcon name, int color, int size) {
            this.name = name;
            this.size = size;
            paint.setColor(color);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { paint.setColorFilter(cf); }
        @SuppressWarnings("deprecation")
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }

        @Override public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float s = Math.min(b.width(), b.height()) / 24f;
            if (s <= 0f) return;
            paint.setStrokeWidth(2.1f * s);
            canvas.save();
            canvas.translate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f);
            android.graphics.Path p = new android.graphics.Path();
            switch (name) {
                case BACK -> {
                    p.moveTo(19 * s, 12 * s); p.lineTo(5 * s, 12 * s);
                    p.moveTo(11 * s, 6 * s); p.lineTo(5 * s, 12 * s); p.lineTo(11 * s, 18 * s);
                }
                case UNDO -> {
                    p.moveTo(9 * s, 7 * s); p.lineTo(4 * s, 11 * s); p.lineTo(9 * s, 15 * s);
                    p.moveTo(4 * s, 11 * s); p.lineTo(14.5f * s, 11 * s);
                    p.cubicTo(18 * s, 11 * s, 20 * s, 13 * s, 20 * s, 16 * s);
                    p.cubicTo(20 * s, 18.5f * s, 18 * s, 20 * s, 15 * s, 20 * s);
                    p.lineTo(12 * s, 20 * s);
                }
                case REDO -> {
                    p.moveTo(15 * s, 7 * s); p.lineTo(20 * s, 11 * s); p.lineTo(15 * s, 15 * s);
                    p.moveTo(20 * s, 11 * s); p.lineTo(9.5f * s, 11 * s);
                    p.cubicTo(6 * s, 11 * s, 4 * s, 13 * s, 4 * s, 16 * s);
                    p.cubicTo(4 * s, 18.5f * s, 6 * s, 20 * s, 9 * s, 20 * s);
                    p.lineTo(12 * s, 20 * s);
                }
                case SEARCH -> {
                    canvas.drawCircle(10.5f * s, 10.5f * s, 6.2f * s, paint);
                    p.moveTo(15.2f * s, 15.2f * s); p.lineTo(20 * s, 20 * s);
                }
                case WRAP -> {
                    p.moveTo(4 * s, 6 * s); p.lineTo(20 * s, 6 * s);
                    p.moveTo(4 * s, 12 * s); p.lineTo(16.5f * s, 12 * s);
                    p.cubicTo(19 * s, 12 * s, 20 * s, 13.5f * s, 20 * s, 15.5f * s);
                    p.cubicTo(20 * s, 17.5f * s, 19 * s, 19 * s, 16.5f * s, 19 * s);
                    p.lineTo(12 * s, 19 * s);
                    p.moveTo(14.5f * s, 16.5f * s); p.lineTo(12 * s, 19 * s); p.lineTo(14.5f * s, 21.5f * s);
                    p.moveTo(4 * s, 18 * s); p.lineTo(8.5f * s, 18 * s);
                }
                case JUMP -> {
                    p.moveTo(9 * s, 4 * s); p.lineTo(7 * s, 20 * s);
                    p.moveTo(17 * s, 4 * s); p.lineTo(15 * s, 20 * s);
                    p.moveTo(4 * s, 9 * s); p.lineTo(20 * s, 9 * s);
                    p.moveTo(3 * s, 15 * s); p.lineTo(19 * s, 15 * s);
                }
                case PREV -> {
                    p.moveTo(6 * s, 15 * s); p.lineTo(12 * s, 9 * s); p.lineTo(18 * s, 15 * s);
                }
                case NEXT -> {
                    p.moveTo(6 * s, 9 * s); p.lineTo(12 * s, 15 * s); p.lineTo(18 * s, 9 * s);
                }
            }
            canvas.drawPath(p, paint);
            canvas.restore();
        }
    }

    Button chipButton(String label, String desc, int fg, int bg, int border) {
        Button b = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setContentDescription(desc);
        b.setTooltipText(desc);
        b.setMinWidth(dp(48)); b.setMinimumWidth(dp(48));
        b.setMinHeight(dp(48)); b.setMinimumHeight(dp(48));
        b.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable d = roundRect(bg, 8);
        d.setStroke(Math.max(1, dp(1)), border);
        android.graphics.drawable.RippleDrawable ripple = new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((fg & 0xffffff) | 0x20000000),
                d, roundRect(0xFFFFFFFF, 8));
        b.setBackground(new android.graphics.drawable.InsetDrawable(ripple, 0, dp(7), 0, dp(7)));
        return b;
    }

    LinearLayout.LayoutParams chipParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginStart(dp(4));
        return p;
    }

    EditText compactInput(String hint, int fg, int fgSub, int bg, int border) {
        EditText e = new EditText(activity);
        e.setHint(hint);
        e.setTextSize(14);
        e.setSingleLine(true);
        e.setMinHeight(dp(48));
        e.setTextColor(fg);
        e.setHintTextColor(fgSub);
        e.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable d = roundRect(bg, 8);
        d.setStroke(Math.max(1, dp(1)), border);
        e.setBackground(new android.graphics.drawable.InsetDrawable(d, 0, dp(5), 0, dp(5)));
        return e;
    }

    GradientDrawable roundRect(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
