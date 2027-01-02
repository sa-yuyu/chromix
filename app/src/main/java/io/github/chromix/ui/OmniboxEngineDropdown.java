// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.chromix.R;
import io.github.chromix.host.SearchEnginePolicy.Engine;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Chrome-style M3 ListMenu dropdown anchored to the leading Omnibox StatusView icon. */
final class OmniboxEngineDropdown {
    private static final int PAGE_CLASS_HUB = 29;
    private static final int PAGE_CLASS_HUB_SEARCH = 40;
    private static final long REOPEN_GUARD_MS = 180L;

    interface IconLoader {
        Bitmap builtIn(Engine engine);
        void fetch(Engine engine, Consumer<Bitmap> callback);
    }

    private final Context host;
    private final IconLoader icons;
    private final BiConsumer<Engine, Boolean> onSelect;
    private final Consumer<Engine> onLongPress;
    private final Runnable onManage;
    private final Map<String, Bitmap> iconCache = new HashMap<>();
    private final int[] anchorLoc = new int[2];
    private final Rect visibleFrame = new Rect();

    private PopupWindow popup;
    private int generation;
    private long lastDismissUptime;
    private WeakReference<View> lastDismissAnchor = new WeakReference<>(null);

    OmniboxEngineDropdown(Context host, IconLoader icons,
            BiConsumer<Engine, Boolean> onSelect,
            Consumer<Engine> onLongPress,
            Runnable onManage) {
        this.host = host;
        this.icons = icons;
        this.onSelect = onSelect;
        this.onLongPress = onLongPress;
        this.onManage = onManage;
    }

    boolean isShowing() {
        return popup != null && popup.isShowing();
    }

    void dismiss() {
        if (popup != null) {
            PopupWindow active = popup;
            popup = null;
            generation++;
            try {
                if (active.isShowing()) active.dismiss();
            } catch (IllegalArgumentException ignored) {
                // Window token may already be gone during Activity teardown.
            }
        }
    }

    void clearIconCache() {
        iconCache.clear();
    }

    Bitmap cachedIcon(String keyword) {
        if (keyword == null || keyword.isEmpty()) return null;
        Bitmap bmp = iconCache.get(keyword);
        return bmp != null && !bmp.isRecycled() ? bmp : null;
    }

    void cacheIcon(String keyword, Bitmap bmp) {
        if (keyword == null || keyword.isEmpty() || bmp == null || bmp.isRecycled()) return;
        iconCache.put(keyword, bmp);
    }

    void toggle(View anchor, List<Engine> engines, String activeKeyword, boolean incognito) {
        if (isShowing()) {
            dismiss();
            return;
        }
        long elapsed = SystemClock.uptimeMillis() - lastDismissUptime;
        if (elapsed >= 0 && elapsed < REOPEN_GUARD_MS && lastDismissAnchor.get() == anchor) {
            return;
        }
        show(anchor, engines, activeKeyword, incognito);
    }

    void show(View anchor, List<Engine> engines, String activeKeyword, boolean incognito) {
        if (anchor == null || !anchor.isAttachedToWindow() || anchor.getWindowToken() == null
                || engines == null || engines.isEmpty()) {
            return;
        }
        dismiss();
        int currentGen = ++generation;
        Context context = anchor.getContext();
        Context themed = NativeUi.settingsContext(context);
        Colors c = colors(themed, incognito);

        anchor.getWindowVisibleDisplayFrame(visibleFrame);
        anchor.getLocationOnScreen(anchorLoc);
        int anchorLeft = anchorLoc[0];
        int anchorRight = anchorLeft + anchor.getWidth();
        int anchorTop = anchorLoc[1];
        int anchorBottom = anchorTop + anchor.getHeight();
        int visibleWidth = Math.max(dp(themed, 208), visibleFrame.width());
        int gapPx = dp(themed, 4);
        int edgePx = dp(themed, 8);
        int marginPx = dp(themed, 12);

        String defaultBadge = ModuleStrings.string(context, R.string.search_engine_default_badge);
        String activeDesc = ModuleStrings.string(context, R.string.search_engine_active_desc);
        String defaultDesc = ModuleStrings.string(context, R.string.search_engine_default_desc);
        String manageLabel = ModuleStrings.string(context, R.string.manage_search_engines);
        String normalizedActive = activeKeyword == null ? "" : activeKeyword;
        boolean hasActive = !normalizedActive.isEmpty();

        int desiredWidth = estimateMenuWidth(themed, engines, defaultBadge, manageLabel);
        int popupWidth = resolvePopupWidth(desiredWidth, dp(themed, 208), dp(themed, 260),
                visibleWidth, dp(themed, 16));

        float radiusPx = dp(themed, UiMetrics.MENU_RADIUS);
        LinearLayout card = new LinearLayout(themed);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(0, 0, 0, 0);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        card.setClipToOutline(true);

        LinearLayout list = new LinearLayout(themed);
        list.setOrientation(LinearLayout.VERTICAL);

        for (Engine engine : engines) {
            boolean isActive = hasActive ? engine.keyword().equalsIgnoreCase(normalizedActive) : engine.isDefault();
            list.addView(buildEngineRow(themed, engine, isActive, currentGen, c,
                    defaultBadge, activeDesc, defaultDesc));
        }

        View divider = new View(themed);
        divider.setBackgroundColor(c.divider);
        int dividerHeight = Math.max(1, dp(themed, 1) / 2);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dividerHeight);

        View footer = buildFooterRow(themed, manageLabel, c);

        int widthSpec = View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY);
        int unspec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        footer.measure(widthSpec, unspec);
        int chromeHeight = dividerHeight + footer.getMeasuredHeight();
        int spaceBelow = Math.max(0, visibleFrame.bottom - anchorBottom - gapPx - edgePx);
        int spaceAbove = Math.max(0, anchorTop - visibleFrame.top - gapPx - edgePx);
        int available = Math.max(spaceAbove, spaceBelow);
        int popupHeight;
        list.measure(widthSpec, unspec);
        if (needsHorizontalList(available, chromeHeight, list.getChildAt(0).getMeasuredHeight(),
                list.getChildCount() > 1 ? list.getChildAt(1).getMeasuredHeight() : 0)) {
            // The keyboard can leave room for only one row. Share that row with
            // the management action and scroll all items along the wider axis.
            list.setOrientation(LinearLayout.HORIZONTAL);
            list.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < list.getChildCount(); i++) {
                list.getChildAt(i).getLayoutParams().width = popupWidth;
            }
            list.addView(divider, new LinearLayout.LayoutParams(dividerHeight, ViewGroup.LayoutParams.MATCH_PARENT));
            list.addView(footer, new LinearLayout.LayoutParams(popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT));
            HorizontalScrollView strip = new HorizontalScrollView(themed);
            strip.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            strip.addView(list, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            list.measure(unspec, unspec);
            popupWidth = Math.min(list.getMeasuredWidth(), visibleWidth - 2 * marginPx);
            popupHeight = Math.min(available, list.getMeasuredHeight());
            if (popupWidth <= 0 || popupHeight <= 0) return;
            card.addView(strip, new LinearLayout.LayoutParams(popupWidth, popupHeight));
        } else {
            ScrollView scroll = new ScrollView(themed);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            scroll.addView(list, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            int scrollHeight = Math.min(list.getMeasuredHeight(), available - chromeHeight);
            card.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, scrollHeight));
            card.addView(divider, divLp);
            card.addView(footer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            popupHeight = chromeHeight + scrollHeight;
        }
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(c.surface);
        cardBg.setCornerRadius(radiusPx);
        if (c.stroke != Color.TRANSPARENT) {
            cardBg.setStroke(Math.max(1, dp(themed, 1) / 2), c.stroke);
        }

        // An idle NTP has no input session to preserve. Let the popup consume
        // Back there, while a focused omnibox must retain its keyboard.
        View focus = anchor.getRootView().findFocus();
        boolean editing = focus instanceof EditText;
        PopupWindow window = new PopupWindow(card, popupWidth, popupHeight, !editing);
        window.setBackgroundDrawable(cardBg);
        window.setElevation(dp(themed, 4));
        window.setClippingEnabled(true);
        window.setOutsideTouchable(true);
        window.setTouchable(true);
        window.setInputMethodMode(editing ? PopupWindow.INPUT_METHOD_NEEDED : PopupWindow.INPUT_METHOD_NOT_NEEDED);
        WeakReference<View> anchorRef = new WeakReference<>(anchor);
        ViewTreeObserver tree = anchor.getViewTreeObserver();
        ViewTreeObserver.OnPreDrawListener watch = focus instanceof EditText editor
                ? watchEditor(editor, anchor, anchorTop, window) : null;
        View.OnAttachStateChangeListener detach = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                try { window.dismiss(); } catch (IllegalArgumentException ignored) {}
            }
        };
        window.setOnDismissListener(() -> {
            anchor.removeOnAttachStateChangeListener(detach);
            if (watch != null && tree.isAlive()) tree.removeOnPreDrawListener(watch);
            lastDismissUptime = SystemClock.uptimeMillis();
            lastDismissAnchor = anchorRef;
            if (popup == window) {
                popup = null;
                generation++;
            }
        });

        boolean rtl = anchor.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int x = resolvePopupX(anchorLeft, anchorRight, visibleFrame.left, visibleFrame.right,
                popupWidth, marginPx, rtl);
        int y = resolvePopupY(anchorTop, anchorBottom, visibleFrame.top, visibleFrame.bottom,
                popupHeight, gapPx);

        popup = window;
        try {
            anchor.addOnAttachStateChangeListener(detach);
            window.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
            if (watch != null && tree.isAlive()) tree.addOnPreDrawListener(watch);
        } catch (RuntimeException ignored) {
            anchor.removeOnAttachStateChangeListener(detach);
            popup = null;
        }
    }

    // A non-focusable popup receives neither IME edits nor Back when it hides the keyboard.
    // Check the final text after Chrome has applied autocomplete and composing spans.
    static ViewTreeObserver.OnPreDrawListener watchEditor(EditText editor, View anchor, int top, PopupWindow window) {
        CharSequence initText = editor.getText();
        String initial = initText == null ? "" : initText.toString();
        int jitter = dp(anchor.getContext(), 4);
        int[] position = new int[2];
        return () -> {
            anchor.getLocationOnScreen(position);
            CharSequence cur = editor.getText();
            String current = cur == null ? "" : cur.toString();
            if (!editor.hasFocus() || Math.abs(position[1] - top) > jitter || !initial.contentEquals(current)) {
                try { window.dismiss(); } catch (IllegalArgumentException ignored) {}
            }
            return true;
        };
    }

    static boolean needsHorizontalList(int available, int footer, int firstRow, int secondRow) {
        return available < footer + firstRow + secondRow;
    }

    private int estimateMenuWidth(Context themed, List<Engine> engines,
            String defaultBadge, String manageLabel) {
        TextPaint titlePaint = new TextPaint();
        titlePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titlePaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, UiMetrics.ROW_TITLE, themed.getResources().getDisplayMetrics()));
        TextPaint badgePaint = new TextPaint();
        badgePaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        badgePaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, UiMetrics.CAPTION, themed.getResources().getDisplayMetrics()));

        int padAndIcon = dp(themed, 16 + UiMetrics.MENU_ICON + 16 + 16);
        int checkExtra = dp(themed, 10 + 18);
        int badgeExtra = dp(themed, 8) + (int) Math.ceil(badgePaint.measureText(defaultBadge));

        int max = padAndIcon + (int) Math.ceil(titlePaint.measureText(manageLabel));
        for (Engine engine : engines) {
            int row = padAndIcon + (int) Math.ceil(titlePaint.measureText(engine.displayName())) + checkExtra;
            if (engine.isDefault()) row += badgeExtra;
            if (row > max) max = row;
        }
        return max;
    }

    private View buildEngineRow(Context themed, Engine engine,
            boolean isActive, int gen, Colors c, String defaultBadge, String activeDesc, String defaultDesc) {
        LinearLayout row = new LinearLayout(themed);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(themed, UiMetrics.CONTROL_HEIGHT));
        row.setPaddingRelative(dp(themed, 16), dp(themed, 12), dp(themed, 16), dp(themed, 12));

        Drawable contentBg = isActive ? new ColorDrawable(c.selectedBg) : null;
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf((c.primary & 0x00ffffff) | 0x1F000000),
                contentBg, new ColorDrawable(Color.WHITE)));

        String desc = engine.displayName();
        if (engine.isDefault()) desc += ", " + defaultDesc;
        if (isActive) desc += ", " + activeDesc;
        row.setContentDescription(desc);
        row.setSelected(isActive);

        int iconSize = dp(themed, UiMetrics.MENU_ICON);
        ImageView iconView = new ImageView(themed);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        Bitmap builtIn = icons.builtIn(engine);
        if (builtIn != null && !builtIn.isRecycled()) {
            iconView.setImageBitmap(builtIn);
        } else {
            Bitmap cached = cachedIcon(engine.keyword());
            if (cached != null) {
                iconView.setImageBitmap(cached);
            } else {
                iconView.setImageDrawable(new MonogramDrawable(
                        c.monogramBg, c.monogramFg, engine.displayName(), iconSize));
                icons.fetch(engine, bmp -> {
                    if (bmp == null || bmp.isRecycled()) return;
                    cacheIcon(engine.keyword(), bmp);
                    if (generation != gen) return;
                    iconView.setImageBitmap(bmp);
                });
            }
        }
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
        iconLp.setMarginEnd(dp(themed, 16));
        row.addView(iconView, iconLp);

        TextView label = new TextView(themed);
        label.setText(engine.displayName());
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiMetrics.ROW_TITLE);
        label.setTypeface(Typeface.create(isActive ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        label.setTextColor(isActive ? c.selectedFg : c.onSurface);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (engine.isDefault()) {
            TextView badge = new TextView(themed);
            badge.setText(defaultBadge);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiMetrics.CAPTION);
            badge.setTextColor(isActive ? c.selectedFg : c.onSurfaceVariant);
            badge.setSingleLine(true);
            badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeLp.setMarginStart(dp(themed, 8));
            row.addView(badge, badgeLp);
        }

        if (isActive) {
            ImageView check = new ImageView(themed);
            ChromeUiIcon checkIcon = new ChromeUiIcon(themed, Icon.SAVE);
            checkIcon.setTint(c.selectedFg);
            check.setImageDrawable(checkIcon);
            check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(dp(themed, 18), dp(themed, 18));
            checkLp.setMarginStart(dp(themed, 10));
            row.addView(check, checkLp);
        }

        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setOnClickListener(v -> {
            dismiss();
            onSelect.accept(engine, isActive);
        });
        if (!engine.isDefault()) {
            row.setOnLongClickListener(v -> {
                dismiss();
                onLongPress.accept(engine);
                return true;
            });
        }
        return row;
    }

    private View buildFooterRow(Context themed, String manageLabel, Colors c) {
        LinearLayout row = new LinearLayout(themed);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(themed, UiMetrics.CONTROL_HEIGHT));
        row.setPaddingRelative(dp(themed, 16), dp(themed, 12), dp(themed, 16), dp(themed, 12));
        row.setBackground(new RippleDrawable(
                ColorStateList.valueOf((c.primary & 0x00ffffff) | 0x1F000000),
                null, new ColorDrawable(Color.WHITE)));

        ImageView gear = new ImageView(themed);
        ChromeUiIcon gearIcon = new ChromeUiIcon(themed, Icon.SETTINGS);
        gearIcon.setTint(c.onSurfaceVariant);
        gear.setImageDrawable(gearIcon);
        gear.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int iconSize = dp(themed, UiMetrics.MENU_ICON);
        LinearLayout.LayoutParams gearLp = new LinearLayout.LayoutParams(iconSize, iconSize);
        gearLp.setMarginEnd(dp(themed, 16));
        row.addView(gear, gearLp);

        TextView label = new TextView(themed);
        label.setText(manageLabel);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiMetrics.ROW_TITLE);
        label.setTextColor(c.onSurface);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setOnClickListener(v -> {
            dismiss();
            onManage.run();
        });
        return row;
    }

    private static Colors colors(Context themed, boolean incognito) {
        if (incognito) {
            return new Colors(
                    0xFF282A2D,
                    0xFF8AB4F8,
                    0xFF394457,
                    0xFFE8EAED,
                    0xFFE8EAED,
                    0xFF9AA0A6,
                    0x24FFFFFF,
                    0x1FFFFFFF,
                    0xFF3C4043,
                    0xFFBDC1C6
            );
        }
        boolean dark = NativeUi.dark(themed);
        return new Colors(
                dark ? NativeUi.surface(themed) : NativeUi.groupSurface(themed),
                NativeUi.accent(themed),
                NativeUi.secondaryContainer(themed),
                NativeUi.onSecondaryContainer(themed),
                NativeUi.color(themed, android.R.attr.textColorPrimary),
                NativeUi.color(themed, android.R.attr.textColorSecondary),
                dark ? NativeUi.outlineVariant(themed) : Color.TRANSPARENT,
                NativeUi.divider(themed),
                NativeUi.surfaceHighest(themed),
                NativeUi.color(themed, android.R.attr.textColorSecondary)
        );
    }

    private record Colors(int surface, int primary, int selectedBg, int selectedFg,
                          int onSurface, int onSurfaceVariant, int stroke, int divider,
                          int monogramBg, int monogramFg) {}

    private static int dp(Context ctx, int value) {
        return NativeUi.dp(ctx, value);
    }

    static int resolvePopupWidth(int desiredWidthPx, int minWidthPx, int maxWidthPx,
            int visibleWidthPx, int edgeMarginPx) {
        int hardMax = Math.max(minWidthPx, Math.min(maxWidthPx, visibleWidthPx - edgeMarginPx * 2));
        return Math.max(minWidthPx, Math.min(desiredWidthPx, hardMax));
    }

    static int resolvePopupY(int anchorTop, int anchorBottom, int visibleTop, int visibleBottom,
            int popupHeight, int gapPx) {
        int spaceBelow = Math.max(0, visibleBottom - anchorBottom - gapPx);
        int spaceAbove = Math.max(0, anchorTop - visibleTop - gapPx);
        if (spaceBelow >= popupHeight || spaceBelow >= spaceAbove) {
            int raw = anchorBottom + gapPx;
            int max = Math.max(visibleTop + gapPx, visibleBottom - popupHeight - gapPx);
            return Math.max(visibleTop + gapPx, Math.min(raw, max));
        }
        int raw = anchorTop - popupHeight - gapPx;
        return Math.max(visibleTop + gapPx, Math.min(raw, Math.max(visibleTop + gapPx, visibleBottom - popupHeight - gapPx)));
    }

    static int resolvePopupX(int anchorLeft, int anchorRight, int visibleLeft, int visibleRight,
            int popupWidth, int marginPx, boolean rtl) {
        int raw = rtl ? (anchorRight - popupWidth) : anchorLeft;
        int min = visibleLeft + marginPx;
        int max = Math.max(min, visibleRight - popupWidth - marginPx);
        return Math.max(min, Math.min(raw, max));
    }

    static boolean shouldShow(boolean switcherEnabled, boolean siteSearchActive, int pageClassification,
            int engineCount, boolean sessionActive) {
        if (!switcherEnabled || !siteSearchActive || !sessionActive || engineCount <= 1) return false;
        return pageClassification != PAGE_CLASS_HUB && pageClassification != PAGE_CLASS_HUB_SEARCH;
    }

    static boolean looksLikeUrl(String raw) {
        if (raw == null) return false;
        String text = raw.trim();
        if (text.isEmpty() || text.indexOf(' ') >= 0) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("chrome://") || lower.startsWith("file://")
                || lower.startsWith("about:") || lower.startsWith("javascript:")
                || lower.startsWith("view-source:")) return true;
        String host = lower;
        int slash = host.indexOf('/');
        if (slash > 0) host = host.substring(0, slash);
        int colon = host.indexOf(':');
        if (colon > 0) {
            String port = host.substring(colon + 1);
            if (isDigits(port)) host = host.substring(0, colon);
        }
        if ("localhost".equals(host) || isIpv4(host)) return true;
        int lastDot = host.lastIndexOf('.');
        if (lastDot > 0 && lastDot < host.length() - 1) {
            String tld = host.substring(lastDot + 1);
            boolean alpha = true;
            for (int i = 0; i < tld.length(); i++) {
                char ch = tld.charAt(i);
                if (!((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z'))) {
                    alpha = false;
                    break;
                }
            }
            if (alpha && tld.length() >= 2) return true;
        }
        return false;
    }

    private static boolean isDigits(String s) {
        if (s.isEmpty() || s.length() > 5) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    private static boolean isIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return false;
            int val = 0;
            for (int i = 0; i < p.length(); i++) {
                char ch = p.charAt(i);
                if (ch < '0' || ch > '9') return false;
                val = val * 10 + (ch - '0');
            }
            if (val > 255) return false;
        }
        return true;
    }

    static String monogram(String name) {
        if (name == null) return "?";
        String trimmed = name.trim();
        if (trimmed.isEmpty()) return "?";
        int cp = trimmed.codePointAt(0);
        return new String(Character.toChars(cp)).toUpperCase(Locale.ROOT);
    }

    /** Calm tonal M3 circular monogram shared by StatusView and dropdown rows while a favicon loads. */
    static final class MonogramDrawable extends Drawable {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String glyph;
        private final int sizePx;

        MonogramDrawable(int bgColor, int fgColor, String displayName, int sizePx) {
            this.glyph = monogram(displayName);
            this.sizePx = Math.max(1, sizePx);
            bgPaint.setColor(bgColor);
            bgPaint.setStyle(Paint.Style.FILL);
            textPaint.setColor(fgColor);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }

        static MonogramDrawable tonal(Context context, boolean incognito, String displayName, int sizePx) {
            if (incognito) {
                return new MonogramDrawable(0xFF3C4043, 0xFFBDC1C6, displayName, sizePx);
            }
            Context themed = context == null ? null : NativeUi.settingsContext(context);
            int bg = themed != null ? NativeUi.surfaceHighest(themed) : 0xFFE8EAED;
            int fg = themed != null ? NativeUi.color(themed, android.R.attr.textColorSecondary) : 0xFF5F6368;
            return new MonogramDrawable(bg, fg, displayName, sizePx);
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float diameter = Math.min(b.width(), b.height());
            canvas.drawCircle(cx, cy, diameter * 0.5f, bgPaint);
            textPaint.setTextSize(diameter * 0.54f);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(glyph, cx, baseline, textPaint);
        }

        @Override public void setAlpha(int alpha) {
            bgPaint.setAlpha(alpha);
            textPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override public void setColorFilter(ColorFilter colorFilter) {
            bgPaint.setColorFilter(colorFilter);
            textPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override public int getIntrinsicWidth() {
            return sizePx;
        }

        @Override public int getIntrinsicHeight() {
            return sizePx;
        }
    }
}
