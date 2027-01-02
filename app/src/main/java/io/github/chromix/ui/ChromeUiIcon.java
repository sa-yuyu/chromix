package io.github.chromix.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.PathShape;
import android.view.View;

/** Module-owned action glyphs in a 24-unit viewport; the enclosing widget supplies tint. */
final class ChromeUiIcon extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int size;
    private final boolean mirror;
    private ColorStateList tint;

    ChromeUiIcon(Context context, Icon name) {
        this(context, name, 20);
    }

    /** App menu glyphs use Chrome's 24dp icon slot; its binder supplies the stateful tint. */
    static ChromeUiIcon menu(Context context, boolean adblock) {
        return new ChromeUiIcon(context, adblock ? Icon.AD_BLOCK : Icon.SCRIPTS, 24);
    }

    static Drawable scriptPlaceholder(Context context) {
        Path sheet = new Path();
        sheet.moveTo(19, 1);
        sheet.lineTo(28, 10);
        sheet.lineTo(28, 27);
        sheet.cubicTo(28, 29.4f, 26.4f, 31, 24, 31);
        sheet.lineTo(8, 31);
        sheet.cubicTo(5.6f, 31, 4, 29.4f, 4, 27);
        sheet.lineTo(4, 5);
        sheet.cubicTo(4, 2.6f, 5.6f, 1, 8, 1);
        sheet.close();

        Path fold = new Path();
        fold.moveTo(19, 1);
        fold.lineTo(19, 7);
        fold.cubicTo(19, 9, 20, 10, 22, 10);
        fold.lineTo(28, 10);
        fold.close();

        Path code = new Path();
        code.moveTo(12.4f, 15.8f);
        code.lineTo(8.6f, 19.7f);
        code.lineTo(12.4f, 23.6f);
        code.moveTo(19.6f, 15.8f);
        code.lineTo(23.4f, 19.7f);
        code.lineTo(19.6f, 23.6f);

        int primary = NativeUi.accent(context);
        int contrast = NativeUi.onAccent(context);
        ShapeDrawable icon = new ShapeDrawable(new PathShape(sheet, 32, 32) {
            @Override public void draw(Canvas canvas, Paint paint) {
                int alpha = paint.getAlpha();
                canvas.save();
                canvas.scale(getWidth() / 32f, getHeight() / 32f);
                paint.setColor(primary);
                paint.setAlpha(alpha);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(sheet, paint);
                paint.setColor(contrast);
                paint.setAlpha(alpha / 3);
                canvas.drawPath(fold, paint);
                paint.setAlpha(alpha);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2.35f);
                paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawPath(code, paint);
                canvas.restore();
            }
        });
        int size = NativeUi.dp(context, 32);
        icon.setIntrinsicWidth(size);
        icon.setIntrinsicHeight(size);
        return icon;
    }

    ChromeUiIcon(Context context, Icon name, int sizeDp) {
        size = Math.round(sizeDp * context.getResources().getDisplayMetrics().density);
        mirror = switch (name) {
            case BACK, FORWARD, CHEVRON_END, UNDO, COMMAND, READ_ALOUD -> true;
            default -> false;
        };
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.8f);
        paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
        switch (name) {
            case SCRIPTS -> {
                // Solid monochrome chevrons, matching Material's 2-unit visual weight.
                paint.setStyle(Paint.Style.FILL);
                line(8, 6, 9.4f, 7.4f, 4.8f, 12, 9.4f, 16.6f, 8, 18, 2, 12); path.close();
                line(16, 6, 22, 12, 16, 18, 14.6f, 16.6f, 19.2f, 12, 14.6f, 7.4f); path.close();
            }
            case AD_BLOCK -> {
                // Outlined shield with a block mark, without implying the current on/off state.
                paint.setStyle(Paint.Style.FILL);
                path.setFillType(Path.FillType.EVEN_ODD);
                line(12, 2, 4, 5, 4, 11);
                path.cubicTo(4, 16.05f, 7.41f, 20.74f, 12, 22);
                path.cubicTo(16.59f, 20.74f, 20, 16.05f, 20, 11);
                path.lineTo(20, 5); path.close();
                line(12, 4.13f, 6, 6.38f, 6, 11);
                path.cubicTo(6, 14.95f, 8.55f, 18.78f, 12, 19.92f);
                path.cubicTo(15.45f, 18.78f, 18, 14.95f, 18, 11);
                path.lineTo(18, 6.38f); path.close();
                path.addRect(8, 10, 16, 12, Path.Direction.CW);
            }
            case SETTINGS -> {
                path.addCircle(12, 12, 4, Path.Direction.CW);
                line(9, 3, 15, 3, 16, 6, 19, 7, 21, 12, 19, 17, 16, 18, 15, 21, 9, 21, 8, 18, 5, 17, 3, 12, 5, 7, 8, 6, 9, 3);
            }
            case PICK_ELEMENT -> {
                line(8, 3, 3, 3, 3, 8); line(16, 3, 21, 3, 21, 8);
                line(3, 16, 3, 21, 8, 21);
                line(11, 10, 13, 21, 16, 17, 21, 15, 11, 10);
            }
            case SEARCH -> { path.addCircle(10, 10, 6, Path.Direction.CW); line(15, 15, 21, 21); }
            case SORT -> {
                line(2, 5, 14, 5); line(2, 11, 11, 11); line(2, 17, 7, 17);
                line(18, 5, 18, 19); line(14, 15, 18, 19, 22, 15);
            }
            case CHECK_UPDATES -> {
                path.addArc(4, 4, 20, 20, 0, 310);
                line(17.5f, 1.5f, 17.5f, 6, 13, 6);
            }
            case MORE -> {
                paint.setStyle(Paint.Style.FILL);
                for (int y : new int[]{5, 12, 19}) path.addCircle(12, y, 1.6f, Path.Direction.CW);
            }
            case COMMAND -> { line(4, 5, 4, 12, 19, 12); line(14, 7, 19, 12, 14, 17); }
            case BACK -> { line(19, 12, 5, 12); line(12, 5, 5, 12, 12, 19); }
            case EXPAND -> line(6, 9, 12, 15, 18, 9);
            case COLLAPSE -> line(6, 15, 12, 9, 18, 15);
            case SAVE -> line(4, 12, 9, 17, 20, 6);
            case LINK -> {
                line(10, 7, 12, 5); path.cubicTo(18, -1, 25, 6, 19, 12); path.lineTo(17, 14);
                line(14, 17, 12, 19); path.cubicTo(6, 25, -1, 18, 5, 12); path.lineTo(7, 10);
                line(8, 16, 16, 8);
            }
            case FILE -> {
                line(14, 3, 5, 3, 5, 21, 19, 21, 19, 8, 14, 3, 14, 8, 19, 8);
                line(8, 13, 16, 13); line(8, 17, 14, 17);
            }
            case HOME -> {
                line(3, 11, 12, 3, 21, 11); line(5, 10, 5, 21, 10, 21, 10, 14, 14, 14, 14, 21, 19, 21, 19, 10);
            }
            case SUPPORT -> {
                line(4, 4, 20, 4, 20, 17, 10, 17, 4, 22, 4, 4);
                line(8, 9, 16, 9); line(8, 13, 13, 13);
            }
            case EDIT -> {
                line(4, 20, 5, 15, 16, 4, 20, 8, 9, 19, 4, 20);
                line(14, 6, 18, 10);
            }
            case EXPORT -> {
                line(12, 15, 12, 3); line(8, 7, 12, 3, 16, 7);
                line(4, 14, 4, 20, 20, 20, 20, 14);
            }
            case DELETE -> {
                line(4, 6, 20, 6); line(9, 6, 9, 3, 15, 3, 15, 6);
                line(6, 6, 7, 21, 17, 21, 18, 6);
                line(10, 10, 10, 17); line(14, 10, 14, 17);
            }
            case SELECT_ALL, DESELECT_ALL -> {
                path.addRect(7, 3, 21, 17, Path.Direction.CW);
                line(3, 7, 3, 21, 17, 21);
                if (name == Icon.SELECT_ALL) line(10, 10, 13, 13, 18, 7);
                else line(10, 10, 18, 10);
            }
            case CLOSE -> { line(6, 6, 18, 18); line(18, 6, 6, 18); }
            case UNDO -> {
                line(9, 4, 4, 9, 9, 14);
                path.moveTo(4, 9); path.lineTo(14, 9);
                path.cubicTo(22, 9, 22, 20, 14, 20); path.lineTo(10, 20);
            }
            case DOWNLOAD -> {
                // Flat Material 3 download arrow + rounded bottom bar.
                paint.setStyle(Paint.Style.FILL);
                line(11, 4, 13, 4, 13, 12.17f, 16.59f, 8.58f, 18, 10, 12, 16, 6, 10, 7.41f, 8.59f, 11, 12.17f);
                path.close();
                path.addRoundRect(5, 18, 19, 20, 1, 1, Path.Direction.CW);
            }
            case UPDATE -> {
                line(12, 3, 12, 16); line(7, 11, 12, 16, 17, 11);
                line(4, 17, 4, 21, 20, 21, 20, 17);
            }
            case DETAILS -> {
                path.addCircle(12, 12, 9, Path.Direction.CW);
                line(12, 11, 12, 16);
                path.addCircle(12, 8, 0.8f, Path.Direction.CW);
            }
            case FOLDER -> {
                paint.setStyle(Paint.Style.FILL);
                line(2, 9, 2, 6);
                path.quadTo(2, 4, 4, 4);
                path.lineTo(10, 4); path.lineTo(12, 6); path.lineTo(20, 6);
                path.quadTo(22, 6, 22, 8);
                path.lineTo(22, 9);
                path.close();
                path.addRoundRect(2, 10, 22, 20, 1.5f, 1.5f, Path.Direction.CW);
            }
            case ADD -> { line(5, 12, 19, 12); line(12, 5, 12, 19); }
            case FORWARD -> { line(5, 12, 19, 12); line(12, 5, 19, 12, 12, 19); }
            case TAB_SWITCHER -> path.addRoundRect(5, 5, 19, 19, 3, 3, Path.Direction.CW);
            case NEW_TAB -> {
                paint.setStyle(Paint.Style.FILL);
                path.addRoundRect(3, 3, 11, 11, 2.25f, 2.25f, Path.Direction.CW);
                path.addRoundRect(13, 3, 21, 11, 2.25f, 2.25f, Path.Direction.CW);
                path.addRoundRect(3, 13, 11, 21, 2.25f, 2.25f, Path.Direction.CW);
                path.addRoundRect(13, 13, 21, 21, 2.25f, 2.25f, Path.Direction.CW);
            }
            case GLOBE -> {
                path.addCircle(12, 12, 8.5f, Path.Direction.CW);
                path.addOval(8.5f, 3.5f, 15.5f, 20.5f, Path.Direction.CW);
                line(3.5f, 12, 20.5f, 12);
            }
            case MENU -> { line(4, 7, 20, 7); line(4, 12, 20, 12); line(4, 17, 20, 17); }
            case BOOKMARK -> { line(6, 4, 18, 4, 18, 20, 12, 16, 6, 20); path.close(); }
            case HISTORY -> {
                path.addCircle(12, 12, 8, Path.Direction.CW);
                line(12, 7.5f, 12, 12, 15.5f, 14);
            }
            case SHARE -> {
                path.addCircle(18, 5, 2.3f, Path.Direction.CW);
                path.addCircle(6, 12, 2.3f, Path.Direction.CW);
                path.addCircle(18, 19, 2.3f, Path.Direction.CW);
                line(8, 10.8f, 16, 6.2f);
                line(8, 13.2f, 16, 17.8f);
            }
            case CHECK -> line(5, 12.5f, 10, 17.5f, 19, 7);
            case ARROW_UP -> { line(12, 19, 12, 5); line(6, 11, 12, 5, 18, 11); }
            case ARROW_DOWN -> { line(12, 5, 12, 19); line(6, 13, 12, 19, 18, 13); }
            case DRAG_HANDLE -> { line(5, 9, 19, 9); line(5, 15, 19, 15); }
            case SCAN -> {
                line(3, 8, 3, 3, 8, 3); line(16, 3, 21, 3, 21, 8);
                line(3, 16, 3, 21, 8, 21); line(16, 21, 21, 21, 21, 16);
                path.addRect(7, 7, 10, 10, Path.Direction.CW);
                path.addRect(14, 7, 17, 10, Path.Direction.CW);
                path.addRect(7, 14, 10, 17, Path.Direction.CW);
                line(14, 14, 16, 14, 16, 16, 17, 16);
            }
            case FLASHLIGHT -> {
                line(5, 3, 19, 3, 19, 7, 15, 11, 15, 21, 9, 21, 9, 11, 5, 7, 5, 3);
                line(5, 7, 19, 7); line(12, 13, 12, 14);
            }
            case PHOTO -> {
                path.addRoundRect(3, 3, 21, 21, 2, 2, Path.Direction.CW);
                line(3, 17, 8, 12, 12, 16, 15, 13, 21, 19);
                path.addCircle(16, 8, 1, Path.Direction.CW);
            }
            case STAR -> {
                line(12, 3.2f, 14.7f, 8.7f, 20.8f, 9.6f, 16.4f, 13.9f, 17.4f, 19.9f,
                        12, 17.0f, 6.6f, 19.9f, 7.6f, 13.9f, 3.2f, 9.6f, 9.3f, 8.7f);
                path.close();
            }
            case TRANSLATE -> {
                line(3.5f, 6.5f, 12.5f, 6.5f);
                line(8, 4, 8, 6.5f);
                line(10.8f, 6.5f, 6.2f, 14.2f, 4, 16.2f);
                line(5.8f, 10.2f, 10.8f, 15.2f);
                line(12.2f, 20, 16.2f, 10, 20.2f, 20);
                line(13.6f, 16.6f, 18.8f, 16.6f);
            }
            case READ_ALOUD -> {
                line(3, 9, 7, 9, 12, 5, 12, 19, 7, 15, 3, 15);
                path.close();
                path.moveTo(15.5f, 9);
                path.quadTo(18, 12, 15.5f, 15);
                path.moveTo(18.5f, 6);
                path.quadTo(23.5f, 12, 18.5f, 18);
            }
            case READER -> {
                path.moveTo(3, 5);
                path.quadTo(7, 3, 12, 5.5f);
                path.quadTo(17, 3, 21, 5);
                path.lineTo(21, 19);
                path.quadTo(17, 17, 12, 19.5f);
                path.quadTo(7, 17, 3, 19);
                path.close();
                line(12, 5.5f, 12, 19);
            }
            case PRIVATE -> {
                line(3, 11, 21, 11);
                line(6, 11, 8, 4, 12, 5, 16, 4, 18, 11);
                path.addCircle(7, 17, 3, Path.Direction.CW);
                path.addCircle(17, 17, 3, Path.Direction.CW);
                line(10, 16.5f, 14, 16.5f);
            }
            case DESKTOP -> {
                path.addRoundRect(3, 4, 21, 16, 2, 2, Path.Direction.CW);
                line(12, 16, 12, 20);
                line(8, 20, 16, 20);
            }
            case CHEVRON_END -> line(9, 6, 15, 12, 9, 18);
            case RECENT_TABS -> {
                line(4, 15, 4, 6, 18, 6);
                line(2, 18, 13, 18);
                path.addRoundRect(15, 9, 21, 18, 1, 1, Path.Direction.CW);
            }
            case GRID_VIEW -> {
                path.addRoundRect(4, 4, 11, 11, 1.8f, 1.8f, Path.Direction.CW);
                path.addRoundRect(13, 4, 20, 11, 1.8f, 1.8f, Path.Direction.CW);
                path.addRoundRect(4, 13, 11, 20, 1.8f, 1.8f, Path.Direction.CW);
                path.addRoundRect(13, 13, 20, 20, 1.8f, 1.8f, Path.Direction.CW);
            }
            case LIST_VIEW -> {
                line(4.5f, 7, 19.5f, 7);
                line(4.5f, 12, 19.5f, 12);
                line(4.5f, 17, 19.5f, 17);
            }
        }
    }

    private void line(float... points) {
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
    }

    @Override public void draw(Canvas canvas) {
        canvas.save(); canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        if (mirror && getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
            canvas.scale(-1f, 1f, 12f, 0f);
        }
        canvas.drawPath(path, paint); canvas.restore();
    }
    @Override public boolean isAutoMirrored() { return mirror; }
    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override public void setTintList(ColorStateList value) { tint = value; onStateChange(getState()); }
    @Override public boolean isStateful() { return tint != null && tint.isStateful(); }
    @Override protected boolean onStateChange(int[] state) {
        if (tint == null) return false;
        paint.setColor(tint.getColorForState(state, tint.getDefaultColor()));
        invalidateSelf(); return true;
    }
    @Override public void setAlpha(int value) { paint.setAlpha(value); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter value) { paint.setColorFilter(value); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
