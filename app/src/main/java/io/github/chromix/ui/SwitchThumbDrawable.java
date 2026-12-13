package io.github.chromix.ui;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/** A centered handle with no optical insets that could shrink the platform Switch's track. */
final class SwitchThumbDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ColorStateList colors;
    private final int width, height;
    private int color, alpha = 255;
    private boolean checked;

    SwitchThumbDrawable(ColorStateList colors, int width, int height) {
        this.colors = colors; this.width = width; this.height = height;
        color = colors.getDefaultColor();
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        paint.setColor(color);
        paint.setAlpha(Color.alpha(color) * alpha / 255);
        float maxDiameter = Math.min(bounds.width(), bounds.height());
        float diameter = checked ? maxDiameter : maxDiameter * (16f / 24f);
        canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), diameter / 2f, paint);
    }
    @Override public int getIntrinsicWidth() { return width; }
    @Override public int getIntrinsicHeight() { return height; }
    @Override public boolean isStateful() { return colors.isStateful(); }
    @Override protected boolean onStateChange(int[] state) {
        boolean nextChecked = false;
        if (state != null) {
            for (int attr : state) {
                if (attr == android.R.attr.state_checked) {
                    nextChecked = true;
                    break;
                }
            }
        }
        int next = colors.getColorForState(state, colors.getDefaultColor());
        if (next == color && nextChecked == checked) return false;
        color = next;
        checked = nextChecked;
        invalidateSelf();
        return true;
    }
    @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter value) { paint.setColorFilter(value); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
