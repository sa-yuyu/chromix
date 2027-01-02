// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import io.github.chromix.R;
import io.github.chromix.host.BrowserTabs;
import io.github.chromix.host.BrowserTabs.Group;
import io.github.chromix.host.BrowserTabs.Tab;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.HostReflection;
import io.github.chromix.ui.TabSheetPosition.Mode;
import io.github.chromix.ui.TabSheetPosition.Sort;
import java.lang.ref.WeakReference;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.WeakHashMap;

/** Independent tab switcher with unified regular/group view, compact visual cards, search, and floating capsule dock. */
final class TabSheet extends Dialog {
    private static final WeakHashMap<Activity, WeakReference<TabSheet>> activeSheets = new WeakHashMap<>();
    private static final int MIN_LIST_HEIGHT = 180;
    private static final int DOCK_CLEARANCE_DP = 76;
    private static Typeface mediumTypeface() { return Typeface.create("sans-serif-medium", Typeface.NORMAL); }
    private interface Action { void run() throws Exception; }

    private final Activity activity;
    private Context ctx;
    private int lastUiMode;
    private final Resources strings;
    private TabGroupColors colors;
    private final Runnable nativeTabs;
    private final boolean fromAddressBar;
    private static final ThreadLocal<View> addressAdd = new ThreadLocal<>();

    static View addressAddAnchor() { return addressAdd.get(); }
    private final LinearLayout card;
    private final LinearLayout header;
    private final LinearLayout searchBox;
    private final EditText searchInput;
    private final ImageView searchClear;
    private final FrameLayout content;
    private final LinearLayout dockFade;
    private final LinearLayout dockRow;
    private final TabList rows;
    private final TextView empty;
    private final Rows adapter = new Rows();
    private int primary, secondary, accent, selected, selectedText, panel, cardSurface, hairline, dockBg;
    private final GradientDrawable surface;
    private final View handle;
    private Dialog prompt;
    private Mode mode;
    private Sort sort = Sort.ORIGINAL;
    private Object inside;
    private boolean cardGrid;
    private boolean searchOpen;
    private String searchQuery = "";
    private BrowserTabs model;
    private final List<Group> groups = new ArrayList<>();
    private final List<Tab> tabs = new ArrayList<>();
    private final List<Object> items = new ArrayList<>();
    private final WeakHashMap<Bitmap, Integer> tintCache = new WeakHashMap<>();
    private int regularCount;
    private int privateCount = -1;

    static boolean open(Activity owner, NativeUi material, LinearLayout bar, Runnable nativeTabs) {
        try {
            dismissIfActivity(owner);
            TabSheet sheet = new TabSheet(owner, bar, nativeTabs);
            sheet.render(false);
            if (!BottomSheet.show(owner, sheet, sheet.card)) return false;
            EdgeToEdgeDialog.syncSheetNavigationBar(sheet, sheet.mode == Mode.PRIVATE || NativeUi.dark(sheet.ctx));
            activeSheets.put(owner, new WeakReference<>(sheet));
            return true;
        } catch (Exception | LinkageError unsupported) {
            return false;
        }
    }

    static void dismissIfActivity(Activity activity) {
        WeakReference<TabSheet> ref = activeSheets.get(activity);
        TabSheet sheet = ref == null ? null : ref.get();
        if (sheet != null) sheet.dismiss();
        else activeSheets.remove(activity);
    }

    static void reset() {
        for (WeakReference<TabSheet> ref : new ArrayList<>(activeSheets.values())) {
            TabSheet sheet = ref == null ? null : ref.get();
            if (sheet != null) sheet.dismiss();
        }
        activeSheets.clear();
    }

    private TabSheet(Activity owner, LinearLayout bar, Runnable nativeTabs) throws Exception {
        super(NativeUi.settingsContext(owner));
        activity = owner;
        this.nativeTabs = nativeTabs;
        fromAddressBar = bar == null;
        ctx = NativeUi.settingsContext(owner);
        Configuration cfg = owner.getResources().getConfiguration();
        lastUiMode = cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        cardGrid = cfg.fontScale < 1.3f && cfg.smallestScreenWidthDp >= 320;
        strings = ModuleStrings.forHost(owner);
        Object active = ChromeHost.activeTab(owner);
        boolean incognito = active != null && ChromeHost.incognito(active);
        inside = active == null || incognito ? null : HostReflection.callMethod(active, "getTabGroupId");
        mode = Mode.initial(incognito, inside);

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setTitle(s(R.string.bottom_bar_action_tab_switcher));

        card = new TabSheetSwipe(ctx) {
            @Override boolean canStart(float y) {
                return inside == null && !searchOpen && y >= header.getTop() && y < content.getBottom() - dp(68);
            }

            @Override void drag(float dx) {
                if (inside != null) return;
                int step = dx < 0 ? 1 : -1;
                boolean edge = mode.adjacent(step, rtl()) == mode;
                rows.animate().cancel();
                rows.setTranslationX(dx * (edge ? .055f : .22f));
            }

            private boolean rtl() { return getLayoutDirection() == LAYOUT_DIRECTION_RTL; }

            @Override void finish(int step) {
                if (inside == null) switchPage(mode.adjacent(step, rtl()));
            }

            @Override protected void onMeasure(int width, int height) {
                Window hostWindow = activity.getWindow();
                View decor = hostWindow == null ? null : hostWindow.getDecorView();
                int available = decor == null ? 0 : decor.getHeight();
                int cap = (int) (available * .72f);
                if (cap > 0) {
                    int h = MeasureSpec.getMode(height) == MeasureSpec.UNSPECIFIED
                            ? cap : Math.min(cap, MeasureSpec.getSize(height));
                    height = MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST);
                }
                super.onMeasure(width, height);
            }

            @Override protected void onConfigurationChanged(Configuration newConfig) {
                super.onConfigurationChanged(newConfig);
                int uiMode = newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK;
                if (uiMode != lastUiMode) {
                    lastUiMode = uiMode;
                    ctx = NativeUi.settingsContext(activity);
                    colors = null;
                    applyColors(mode == Mode.PRIVATE);
                    renderHeader(inside == null || model == null ? null : model.group(inside), model == null);
                    renderDock(inside == null || model == null ? null : model.group(inside), model == null);
                    adapter.notifyDataSetChanged();
                }
            }
        };

        surface = BottomSheet.sheetBackground(ctx);
        card.setBackground(surface);
        handle = BottomSheet.addHandle(card, this);

        header = new LinearLayout(ctx);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPaddingRelative(dp(16), 0, dp(8), dp(6));
        header.setMinimumHeight(dp(44));
        card.addView(header, -1, -2);

        searchBox = new LinearLayout(ctx);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPaddingRelative(dp(14), 0, dp(6), 0);
        searchBox.setMinimumHeight(dp(42));
        searchBox.setVisibility(View.GONE);
        ImageView searchGlyph = new ImageView(ctx);
        searchGlyph.setImageDrawable(new ChromeUiIcon(ctx, Icon.SEARCH, 18));
        searchGlyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        searchBox.addView(searchGlyph, dp(18), dp(18));
        searchInput = new NativeUi().inputNoAutofill(ctx);
        searchInput.setSingleLine(true);
        searchInput.setBackground(null);
        searchInput.setTextSize(UiMetrics.SUPPORTING);
        searchInput.setHint(s(R.string.tabs_search_hint));
        searchInput.setPaddingRelative(dp(10), 0, dp(6), 0);
        searchInput.setMinimumHeight(dp(42));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s == null ? "" : s.toString();
                searchClear.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                rebuildItems();
                adapter.notifyDataSetChanged();
                updateEmptyText(mode == Mode.PRIVATE && !BrowserTabs.unlocked(activity));
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        searchBox.addView(searchInput, new LinearLayout.LayoutParams(0, -2, 1));
        searchClear = new ImageView(ctx);
        searchClear.setScaleType(ImageView.ScaleType.CENTER);
        searchClear.setImageDrawable(new ChromeUiIcon(ctx, Icon.CLOSE, 16));
        searchClear.setContentDescription(s(R.string.clear_selection));
        searchClear.setVisibility(View.GONE);
        NativeUi.selectable(searchClear, 18);
        NativeUi.pressable(searchClear, 0.90f);
        searchClear.setOnClickListener(v -> searchInput.setText(""));
        searchBox.addView(searchClear, dp(36), dp(36));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, -2);
        searchLp.setMargins(dp(16), 0, dp(16), dp(8));
        card.addView(searchBox, searchLp);

        content = new FrameLayout(ctx);
        content.setMinimumHeight(dp(MIN_LIST_HEIGHT));

        rows = new TabList(ctx);
        rows.setDivider(new ColorDrawable(Color.TRANSPARENT));
        rows.setDividerHeight(dp(cardGrid ? 7 : 4));
        rows.setSelector(new ColorDrawable(Color.TRANSPARENT));
        rows.setClipToPadding(false);
        rows.setPadding(dp(16), dp(2), dp(16), dp(DOCK_CLEARANCE_DP));
        rows.setVerticalScrollBarEnabled(false);
        rows.setAdapter(adapter);
        rows.setItemsCanFocus(true);
        content.addView(rows, -1, -1);

        empty = text(13.5f, secondary);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(16), dp(24), dp(DOCK_CLEARANCE_DP));
        content.addView(empty, -1, -1);
        rows.setEmptyView(empty);

        dockFade = new LinearLayout(ctx);
        dockFade.setOrientation(LinearLayout.VERTICAL);
        dockFade.setPadding(dp(16), dp(22), dp(16), dp(10));
        dockRow = new LinearLayout(ctx);
        dockRow.setGravity(Gravity.CENTER_VERTICAL);
        dockFade.addView(dockRow, -1, dp(UiMetrics.CONTROL_HEIGHT));
        content.addView(dockFade, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        card.addView(content, new LinearLayout.LayoutParams(-1, -2, 1));
    }

    @Override public void dismiss() {
        card.animate().cancel();
        rows.animate().cancel();
        if (prompt != null) {
            Dialog old = prompt;
            prompt = null;
            old.dismiss();
        }
        WeakReference<TabSheet> ref = activeSheets.get(activity);
        if (ref != null && ref.get() == this) activeSheets.remove(activity);
        super.dismiss();
    }

    @Override public void onBackPressed() {
        if (searchOpen) {
            toggleSearch(false);
        } else if (inside != null) {
            runAction(() -> navigate(Mode.REGULAR, null));
        } else {
            super.onBackPressed();
        }
    }

    private int dp(int n) { return NativeUi.dp(ctx, n); }
    private String s(int id, Object... args) { return strings.getString(id, args); }
    private String countLabel(int count) { return strings.getQuantityString(R.plurals.tabs_count, count, count); }
    private String title(Group g) { return TextUtils.isEmpty(g.title()) ? countLabel(g.size()) : g.title(); }
    private Locale locale() { return ModuleStrings.locale(ctx); }
    private TabGroupColors colors() {
        if (colors == null) colors = new TabGroupColors(activity);
        return colors;
    }
    private int color(Group g) { return colors().color(g.color(), mode == Mode.PRIVATE); }

    static int extractAmbientColor(Bitmap icon) {
        if (icon == null || icon.isRecycled()) return 0;
        int w = icon.getWidth(), h = icon.getHeight();
        if (w <= 0 || h <= 0) return 0;
        int stepsX = Math.min(6, w), stepsY = Math.min(6, h);
        long rSum = 0, gSum = 0, bSum = 0;
        int count = 0;
        float[] hsv = new float[3];
        for (int iy = 0; iy < stepsY; iy++) {
            int y = Math.min(h - 1, (iy * 2 + 1) * h / (stepsY * 2));
            for (int ix = 0; ix < stepsX; ix++) {
                int x = Math.min(w - 1, (ix * 2 + 1) * w / (stepsX * 2));
                int px = icon.getPixel(x, y);
                if (Color.alpha(px) < 180) continue;
                Color.colorToHSV(px, hsv);
                if (hsv[1] < 0.22f || hsv[2] < 0.18f || hsv[2] > 0.95f) continue;
                rSum += Color.red(px);
                gSum += Color.green(px);
                bSum += Color.blue(px);
                count++;
            }
        }
        if (count == 0) return 0;
        return Color.rgb((int) (rSum / count), (int) (gSum / count), (int) (bSum / count));
    }

    static int cardSurfaceTint(int rgb, int baseSurface, boolean dark, boolean incognito) {
        if (rgb == 0) return baseSurface;
        int alpha = incognito ? 0x1E : dark ? 0x2E : 0x1A;
        return compositeOver((rgb & 0x00FFFFFF) | (alpha << 24), baseSurface);
    }

    static boolean filterMatches(String query, String title, String domain) {
        if (query == null) return true;
        String needle = query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return true;
        if (title != null && title.toLowerCase(Locale.ROOT).contains(needle)) return true;
        return domain != null && domain.toLowerCase(Locale.ROOT).contains(needle);
    }

    private int cachedAmbient(Bitmap icon) {
        if (icon == null || icon.isRecycled()) return 0;
        Integer cached = tintCache.get(icon);
        if (cached != null) return cached;
        int computed = extractAmbientColor(icon);
        tintCache.put(icon, computed);
        return computed;
    }

    private static int compositeOver(int overlay, int background) {
        int a = (overlay >>> 24) & 0xFF;
        if (a == 255) return overlay;
        int inv = 255 - a;
        int r = (((overlay >>> 16) & 0xFF) * a + ((background >>> 16) & 0xFF) * inv + 127) / 255;
        int g = (((overlay >>> 8) & 0xFF) * a + ((background >>> 8) & 0xFF) * inv + 127) / 255;
        int b = ((overlay & 0xFF) * a + (background & 0xFF) * inv + 127) / 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private GradientDrawable roundedStroke(int fill, int strokeColor, int strokeDp, int radiusDp) {
        GradientDrawable d = NativeUi.shape(ctx, fill, radiusDp);
        if (strokeDp > 0 && strokeColor != Color.TRANSPARENT) {
            d.setStroke(Math.max(1, dp(strokeDp)), strokeColor);
        }
        return d;
    }

    private void runAction(Action action) {
        if (!isShowing() || activity.isDestroyed() || activity.isFinishing()) return;
        try {
            action.run();
        } catch (Exception | LinkageError unavailable) {
            Toast.makeText(activity, s(R.string.unavailable), Toast.LENGTH_SHORT).show();
            dismiss();
        }
    }

    private void switchPage(Mode next) {
        int direction = Integer.compare(next.ordinal(), mode.ordinal());
        if (card.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) direction = -direction;
        rows.animate().cancel();
        rows.setAlpha(1f);
        if (next != mode) {
            if (searchOpen) toggleSearch(false);
            runAction(() -> navigate(next, null));
            if (!isShowing()) return;
            rows.setTranslationX(direction * dp(36));
            rows.setAlpha(.55f);
        }
        if (ValueAnimator.areAnimatorsEnabled()) {
            rows.animate().translationX(0).alpha(1).setDuration(155).start();
        } else {
            rows.setTranslationX(0);
            rows.setAlpha(1);
        }
    }

    private void navigate(Mode next, Object id) throws Exception {
        mode = next;
        inside = id;
        render(false);
    }

    private void toggleSearch(boolean open) {
        searchOpen = open;
        searchBox.setVisibility(open ? View.VISIBLE : View.GONE);
        if (!open) {
            searchQuery = "";
            searchInput.setText("");
            var imm = ctx.getSystemService(InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        } else {
            searchInput.requestFocus();
            searchInput.post(() -> {
                var imm = ctx.getSystemService(InputMethodManager.class);
                if (imm != null && isShowing()) imm.showSoftInput(searchInput, 0);
            });
        }
        Group group = inside == null || model == null ? null : model.group(inside);
        renderHeader(group, mode == Mode.PRIVATE && !BrowserTabs.unlocked(activity));
        rebuildItems();
        adapter.notifyDataSetChanged();
    }

    private void applyColors(boolean secret) {
        if (secret) {
            UiPalette inc = UiPalette.incognito();
            primary = inc.text;
            secondary = inc.secondaryText;
            accent = inc.primary;
            panel = inc.panel;
            cardSurface = inc.surfaceContainer;
            dockBg = inc.surfaceContainer;
            selected = inc.secondaryContainer;
            selectedText = inc.onSecondaryContainer;
            hairline = (inc.outlineVariant & 0x00FFFFFF) | 0x55000000;
            surface.setColor(panel);
            handle.setBackground(NativeUi.shape(ctx, inc.surfaceHighest, UiMetrics.HANDLE_RADIUS));
        } else {
            primary = NativeUi.color(ctx, android.R.attr.textColorPrimary);
            secondary = NativeUi.color(ctx, android.R.attr.textColorSecondary);
            accent = NativeUi.accent(ctx);
            panel = NativeUi.panelSurface(ctx);
            cardSurface = NativeUi.surfaceContainer(ctx);
            dockBg = NativeUi.surfaceContainer(ctx);
            selected = NativeUi.secondaryContainer(ctx);
            selectedText = NativeUi.onSecondaryContainer(ctx);
            hairline = (NativeUi.outlineVariant(ctx) & 0x00FFFFFF) | 0x48000000;
            surface.setColor(panel);
            handle.setBackground(NativeUi.shape(ctx, NativeUi.surfaceHighest(ctx), UiMetrics.HANDLE_RADIUS));
        }
        dockFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{panel, (panel & 0x00FFFFFF) | 0xD8000000, Color.TRANSPARENT}));
        searchBox.setBackground(roundedStroke(cardSurface, hairline, 1, 22));
        ((ImageView) searchBox.getChildAt(0)).setColorFilter(secondary);
        searchInput.setTextColor(primary);
        searchInput.setHintTextColor(secondary);
        searchClear.setColorFilter(secondary);
        if (isShowing()) EdgeToEdgeDialog.syncSheetNavigationBar(this, secret || NativeUi.dark(ctx));
    }

    private void render(boolean keep) throws Exception {
        if (activity.isFinishing() || activity.isDestroyed()) {
            dismiss();
            return;
        }
        int first = rows.getFirstVisiblePosition();
        int top = rows.getChildCount() == 0 ? 0 : rows.getChildAt(0).getTop();
        boolean secret = mode == Mode.PRIVATE;
        applyColors(secret);
        if (secret) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        boolean locked = secret && !BrowserTabs.unlocked(activity);
        model = locked ? null : new BrowserTabs(activity, secret);
        tabs.clear();
        groups.clear();
        Object previousInside = inside;
        if (!locked && model != null) {
            if (inside != null && model.group(inside) == null) inside = null;
            if (!secret && inside == null) {
                groups.addAll(model.groups());
                if (sort == Sort.NAME) groups.sort(Comparator.comparing(this::title, Collator.getInstance(locale())));
                if (sort == Sort.COUNT) groups.sort(Comparator.comparingInt(Group::size).reversed());
                tabs.addAll(model.tabs(null));
                regularCount = tabs.size();
                for (Group g : groups) regularCount += g.size();
                privateCount = readOppositePrivateCount();
            } else if (!secret) {
                tabs.addAll(model.tabs(inside));
                regularCount = model.tabs(null).size();
                for (Group g : model.groups()) regularCount += g.size();
                privateCount = readOppositePrivateCount();
            } else {
                tabs.addAll(model.tabs(null));
                privateCount = tabs.size();
                regularCount = readOppositeRegularCount();
            }
        } else {
            privateCount = -1;
            regularCount = readOppositeRegularCount();
        }
        rebuildItems();
        int selectedRow = findActiveAdapterIndex();
        Group group = inside == null || model == null ? null : model.group(inside);
        searchBox.setVisibility(searchOpen && group == null ? View.VISIBLE : View.GONE);
        renderHeader(group, locked);
        renderDock(group, locked);
        updateEmptyText(locked);
        rows.setDividerHeight(dp(cardGrid ? 7 : 4));
        adapter.notifyDataSetChanged();
        if (keep && Objects.equals(previousInside, inside)) {
            rows.setSelectionFromTop(Math.min(first, Math.max(0, adapter.getCount() - 1)), top);
        } else {
            rows.openAt(selectedRow);
        }
    }

    private int readOppositePrivateCount() {
        if (!BrowserTabs.unlocked(activity)) return -1;
        try { return new BrowserTabs(activity, true).tabs(null).size(); }
        catch (Exception | LinkageError ignored) { return -1; }
    }

    private int readOppositeRegularCount() {
        try {
            BrowserTabs reg = new BrowserTabs(activity, false);
            int total = reg.tabs(null).size();
            for (Group g : reg.groups()) total += g.size();
            return total;
        } catch (Exception | LinkageError ignored) { return 0; }
    }

    private void rebuildItems() {
        items.clear();
        String query = searchOpen ? searchQuery.trim() : "";
        if (mode == Mode.REGULAR && inside == null) {
            for (Group g : groups) {
                if (query.isEmpty() || filterMatches(query, title(g), "") || groupHasMatchingTab(g, query)) {
                    items.add(g);
                }
            }
            for (Tab t : tabs) {
                if (query.isEmpty() || tabMatches(t, query)) items.add(t);
            }
        } else {
            for (Tab t : tabs) {
                if (query.isEmpty() || tabMatches(t, query)) items.add(t);
            }
        }
    }

    private boolean groupHasMatchingTab(Group g, String query) {
        if (model == null) return false;
        for (Tab t : model.tabs(g.id())) {
            if (tabMatches(t, query)) return true;
        }
        return false;
    }

    private boolean tabMatches(Tab tab, String query) {
        if (model == null) return false;
        try {
            BrowserTabs.Page page = model.page(tab);
            return filterMatches(query, page.title(), page.domain());
        } catch (Exception | LinkageError ignored) {
            return false;
        }
    }

    private int findActiveAdapterIndex() {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i) instanceof Tab t && t.selected()) {
                return cardGrid ? i / 2 : i;
            }
        }
        return ListView.INVALID_POSITION;
    }

    private void updateEmptyText(boolean locked) {
        boolean clickable = locked && nativeTabs != null;
        boolean searching = searchOpen && !searchQuery.trim().isEmpty();
        empty.setText(s(locked ? R.string.tabs_locked
                : searching ? R.string.tabs_search_empty
                : mode == Mode.PRIVATE ? R.string.tabs_empty_private : R.string.tabs_empty));
        empty.setTextColor(clickable ? accent : secondary);
        empty.setOnClickListener(clickable ? v -> openNative() : null);
        empty.setClickable(clickable);
    }

    static final class TabList extends ListView {
        private int pending = INVALID_POSITION;

        TabList(Context context) { super(context); }

        void openAt(int selectedIndex) {
            pending = selectedIndex;
            if (pending == INVALID_POSITION) setSelection(0);
            else requestLayout();
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            if (pending != INVALID_POSITION) {
                int space = bottom - top - getListPaddingTop() - getListPaddingBottom();
                int offset = Math.max(0, (space - NativeUi.dp(getContext(), UiMetrics.ROW_HEIGHT)) / 2);
                setSelectionFromTop(pending, offset);
                pending = INVALID_POSITION;
            }
            super.onLayout(changed, left, top, right, bottom);
        }
    }

    private TextView text(float size, int tint) {
        TextView label = new TextView(ctx);
        label.setTextSize(size);
        label.setTextColor(tint);
        label.setSingleLine();
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }

    private ImageView bareHeaderButton(Icon glyph, String description, boolean highlighted, View.OnClickListener click) {
        ImageView btn = new ImageView(ctx);
        btn.setScaleType(ImageView.ScaleType.CENTER);
        ChromeUiIcon icon = new ChromeUiIcon(ctx, glyph, 20);
        int fg = highlighted ? selectedText : primary;
        icon.setTint(fg);
        btn.setImageDrawable(icon);
        int inset = dp(4);
        int radius = highlighted ? 12 : 20;
        btn.setBackground(new InsetDrawable(
                NativeUi.shape(ctx, highlighted ? selected : Color.TRANSPARENT, radius), inset, inset, inset, inset));
        NativeUi.selectable(btn, radius);
        NativeUi.pressable(btn, 0.90f);
        btn.setForeground(new InsetDrawable(btn.getForeground(), inset, inset, inset, inset));
        btn.setContentDescription(description);
        btn.setTooltipText(description);
        btn.setOnClickListener(click);
        return btn;
    }

    private void renderHeader(Group group, boolean locked) {
        header.removeAllViews();
        LinearLayout left = new LinearLayout(ctx);
        left.setGravity(Gravity.CENTER_VERTICAL);
        if (group != null) {
            View dot = new View(ctx);
            dot.setBackground(NativeUi.shape(ctx, color(group), 5));
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
            dotLp.setMarginEnd(dp(8));
            left.addView(dot, dotLp);
            TextView name = text(17, primary);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setText(title(group));
            name.setAccessibilityHeading(true);
            left.addView(name, new LinearLayout.LayoutParams(-2, -2));
            TextView badge = text(11, secondary);
            badge.setText(String.format(locale(), "%d", group.size()));
            badge.setPaddingRelative(dp(8), 0, 0, 0);
            left.addView(badge, new LinearLayout.LayoutParams(-2, -2));
        } else {
            int count = mode == Mode.PRIVATE ? privateCount : regularCount;
            TextView num = text(23, primary);
            num.setTypeface(Typeface.DEFAULT_BOLD);
            num.setFontFeatureSettings("tnum");
            num.setLetterSpacing(-0.04f);
            num.setText(count < 0 ? "—" : String.format(locale(), "%d", count));
            num.setAccessibilityHeading(true);
            left.addView(num, new LinearLayout.LayoutParams(-2, -2));

            TextView caption = text(13, secondary);
            caption.setText(s(mode == Mode.PRIVATE ? R.string.tabs_header_private : R.string.tabs_header_regular));
            caption.setPaddingRelative(dp(6), dp(2), 0, 0);
            left.addView(caption, new LinearLayout.LayoutParams(-2, -2));

            if (mode == Mode.PRIVATE) {
                TextView pill = text(10.5f, secondary);
                pill.setTypeface(mediumTypeface());
                pill.setText(s(R.string.tabs_private_badge));
                pill.setBackground(roundedStroke(Color.TRANSPARENT, hairline, 1, 99));
                pill.setPaddingRelative(dp(8), dp(2), dp(8), dp(2));
                LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
                pillLp.setMarginStart(dp(8));
                left.addView(pill, pillLp);
            }
        }
        header.addView(left, new LinearLayout.LayoutParams(0, -2, 1));

        ImageView viewToggle = bareHeaderButton(
                cardGrid ? Icon.LIST_VIEW : Icon.GRID_VIEW,
                s(cardGrid ? R.string.tabs_view_list : R.string.tabs_view_cards),
                false,
                v -> {
                    cardGrid = !cardGrid;
                    rows.setDividerHeight(dp(cardGrid ? 7 : 4));
                    renderHeader(group, locked);
                    adapter.notifyDataSetChanged();
                });
        header.addView(viewToggle, dp(42), dp(42));

        if (group == null) {
            ImageView searchBtn = bareHeaderButton(Icon.SEARCH, s(R.string.tabs_search_hint),
                    searchOpen, v -> toggleSearch(!searchOpen));
            header.addView(searchBtn, dp(42), dp(42));
        }

        ImageView moreBtn = bareHeaderButton(
                Icon.MORE,
                group != null ? s(R.string.tabs_options, title(group)) : s(R.string.tabs_more),
                group != null ? false : false,
                v -> {
                    if (group != null) options(v, group);
                    else rootMenu(v);
                });
        moreBtn.setEnabled(!locked || group != null || mode == Mode.REGULAR);
        header.addView(moreBtn, dp(42), dp(42));
    }

    private void renderDock(Group group, boolean locked) {
        dockRow.removeAllViews();
        if (group != null) {
            LinearLayout back = new LinearLayout(ctx);
            back.setGravity(Gravity.CENTER);
            back.setBackground(roundedStroke(dockBg, hairline, 1, 24));
            back.setElevation(dp(4));
            ImageView glyph = new ImageView(ctx);
            ChromeUiIcon backIcon = new ChromeUiIcon(ctx, Icon.BACK, 18);
            backIcon.setTint(primary);
            glyph.setImageDrawable(backIcon);
            glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            back.addView(glyph, dp(18), dp(18));
            TextView label = text(13.5f, primary);
            label.setTypeface(mediumTypeface());
            label.setText(s(R.string.tabs_back_all));
            label.setPaddingRelative(dp(6), 0, 0, 0);
            back.addView(label, -2, -2);
            NativeUi.selectable(back, 24);
            NativeUi.pressable(back, 0.96f);
            back.setContentDescription(s(R.string.tabs_back_groups));
            back.setOnClickListener(v -> onBackPressed());
            dockRow.addView(back, new LinearLayout.LayoutParams(0, -1, 1));
        } else {
            LinearLayout switcher = new LinearLayout(ctx);
            switcher.setBackground(roundedStroke(dockBg, hairline, 1, 24));
            switcher.setPadding(dp(4), dp(4), dp(4), dp(4));
            switcher.setElevation(dp(4));
            boolean dark = mode == Mode.PRIVATE || NativeUi.dark(ctx);
            int activeFill = dark ? selected : panel;
            int activeInk = dark ? selectedText : primary;
            for (Mode next : Mode.values()) {
                boolean active = next == mode;
                LinearLayout seg = new LinearLayout(ctx);
                seg.setGravity(Gravity.CENTER);
                if (active) {
                    seg.setBackground(dark ? NativeUi.shape(ctx, activeFill, 20)
                            : roundedStroke(activeFill, hairline, 1, 20));
                }
                seg.setSelected(active);
                TextView name = text(13, active ? activeInk : secondary);
                name.setTypeface(active ? mediumTypeface() : Typeface.DEFAULT);
                name.setText(s(next == Mode.PRIVATE ? R.string.tabs_private : R.string.tabs_regular));
                name.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, TypedValue.COMPLEX_UNIT_SP);
                seg.addView(name, -2, -2);
                int count = next == Mode.PRIVATE ? privateCount : regularCount;
                if (count >= 0) {
                    TextView cnt = text(11, active ? activeInk : secondary);
                    cnt.setFontFeatureSettings("tnum");
                    cnt.setText(String.format(locale(), "%d", count));
                    cnt.setPaddingRelative(dp(5), 0, 0, 0);
                    seg.addView(cnt, -2, -2);
                }
                NativeUi.selectable(seg, 20);
                NativeUi.pressable(seg, 0.96f);
                seg.setOnClickListener(v -> switchPage(next));
                switcher.addView(seg, new LinearLayout.LayoutParams(0, -1, 1));
            }
            dockRow.addView(switcher, new LinearLayout.LayoutParams(0, -1, 1));
        }

        boolean grouped = group != null;
        boolean canAdd = !locked && model != null && (grouped ? model.canAddToGroup() : true);
        FrameLayout fab = addSlot(ctx, mode, grouped, v -> runAction(() -> add(v)), canAdd);
        fab.setElevation(dp(4));
        if (!grouped && mode == Mode.REGULAR && !locked && model != null && model.canCreateGroup()) {
            View target = fab.getChildAt(0);
            target.setOnLongClickListener(v -> {
                runAction(() -> edit(null));
                return true;
            });
        }
        LinearLayout.LayoutParams fabLp = new LinearLayout.LayoutParams(-2, -1);
        fabLp.setMarginStart(dp(10));
        dockRow.addView(fab, fabLp);
    }

    static FrameLayout addSlot(Context ctx, Mode mode, boolean grouped, View.OnClickListener click, boolean enabled) {
        int label = grouped ? R.string.tabs_new_in_group : R.string.tabs_new_short;
        int fill, ink;
        if (mode == Mode.PRIVATE) {
            UiPalette inc = UiPalette.incognito();
            fill = inc.surfaceHighest;
            ink = inc.text;
        } else {
            fill = NativeUi.accent(ctx);
            ink = NativeUi.onAccent(ctx);
        }
        return actionSlot(ctx, Icon.ADD, ModuleStrings.string(ctx, label), click, enabled, fill, ink);
    }

    static FrameLayout actionSlot(Context ctx, Icon glyph, String label, View.OnClickListener click,
            boolean enabled, int fill, int ink) {
        boolean add = glyph == Icon.ADD;
        int size = NativeUi.dp(ctx, UiMetrics.CONTROL_HEIGHT);
        if (!enabled) {
            boolean privatePalette = fill == UiPalette.INCOGNITO_SURFACE_CONTAINER_HIGHEST
                    || fill == UiPalette.INCOGNITO_SURFACE_CONTAINER_HIGH;
            if (privatePalette) {
                UiPalette inc = UiPalette.incognito();
                fill = inc.disabledContainer;
                ink = inc.disabledContent;
            } else {
                fill = NativeUi.disabledContainer(ctx);
                ink = NativeUi.disabledContent(ctx);
            }
        }
        FrameLayout slot = new FrameLayout(ctx);
        LinearLayout target = new LinearLayout(ctx) {
            @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
        };
        target.setGravity(Gravity.CENTER);
        int radius = add ? UiMetrics.FAB_RADIUS : UiMetrics.DOCK_HEIGHT / 2;
        target.setBackground(new RippleDrawable(
                ColorStateList.valueOf((ink & 0xffffff) | 0x32000000),
                NativeUi.shape(ctx, fill, radius), null));
        NativeUi.pressable(target, 0.94f);
        int padding = add ? NativeUi.dp(ctx, 16) : 0;
        target.setPaddingRelative(padding, 0, padding, 0);
        ImageView icon = new ImageView(ctx);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        icon.setImageDrawable(new ChromeUiIcon(ctx, glyph, add ? 20 : 24));
        icon.setColorFilter(ink);
        int iconPx = NativeUi.dp(ctx, add ? 20 : 24);
        target.addView(icon, iconPx, iconPx);
        if (add) {
            TextView text = new TextView(ctx);
            text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            text.setText(label);
            text.setTypeface(mediumTypeface());
            text.setTextSize(UiMetrics.SUPPORTING);
            text.setTextColor(ink);
            text.setSingleLine();
            text.setHorizontallyScrolling(false);
            text.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMarginStart(NativeUi.dp(ctx, 6));
            target.addView(text, lp);
        }
        target.setContentDescription(label);
        target.setTooltipText(label);
        target.setFocusable(true);
        target.setOnClickListener(click);
        target.setEnabled(enabled);
        slot.addView(target, new FrameLayout.LayoutParams(add ? -2 : size, size, Gravity.CENTER));
        return slot;
    }

    private void openNative() {
        dismiss();
        nativeTabs.run();
    }

    private void rootMenu(View anchor) {
        if (model == null) return;
        AnchoredMenu menu = new AnchoredMenu(anchor);
        if (mode == Mode.REGULAR) {
            if (model.canCreateGroup()) {
                menu.add(Icon.ADD, s(R.string.tabs_new_group), false, () -> runAction(() -> edit(null)));
            }
            menu.add(Icon.RECENT_TABS, s(R.string.bottom_menu_label_recent_tabs), false, () -> runAction(() -> {
                model.recentTabs();
                dismiss();
            }));
            if (!groups.isEmpty()) {
                menu.add(Icon.SORT, s(R.string.tabs_by_name), false, () -> runAction(() -> {
                    sort = Sort.NAME;
                    render(false);
                }));
                menu.add(Icon.TAB_SWITCHER, s(R.string.tabs_by_count), false, () -> runAction(() -> {
                    sort = Sort.COUNT;
                    render(false);
                }));
            }
            if (model.canCloseAllGroups()) {
                String close = s(R.string.tabs_close_all_groups);
                menu.add(Icon.CLOSE, close, true, () -> {
                    int count = groups.size();
                    String question = strings.getQuantityString(R.plurals.tabs_confirm_all_groups, count, count);
                    ask(question, null, close, () -> {
                        if (model.closeAllGroups() && !model.closedLastTab()
                                && !activity.isFinishing() && !activity.isDestroyed()) render(false);
                        else dismiss();
                    });
                });
            }
        }
        if (!tabs.isEmpty()) menu.add(Icon.DELETE, s(R.string.tabs_close_all), true, this::closeAll);
        menu.show();
    }

    private void add(View anchor) throws Exception {
        if (fromAddressBar) addressAdd.set(anchor);
        try {
            if (inside != null) model.addToGroup(inside);
            else model.add();
        } finally {
            if (fromAddressBar) addressAdd.remove();
        }
        dismiss();
    }

    private void closeAll() {
        int confirm = mode == Mode.PRIVATE ? R.plurals.tabs_confirm_private : R.plurals.tabs_confirm_regular;
        ask(strings.getQuantityString(confirm, tabs.size(), tabs.size()), null, s(R.string.tabs_close_all), () -> close(null));
    }

    private void close(Tab tab) throws Exception {
        if (!model.close(tab) || model.closedLastTab() || activity.isFinishing() || activity.isDestroyed()) dismiss();
        else render(tab != null);
    }

    private void options(View anchor, Group group) {
        AnchoredMenu menu = new AnchoredMenu(anchor);
        menu.add(Icon.EDIT, s(R.string.tabs_edit_group), false, () -> runAction(() -> edit(group)));
        if (model.canUngroup()) {
            menu.add(Icon.FOLDER, s(R.string.tabs_ungroup), true, () -> runAction(() -> {
                if (model.ungroup(group.id())) navigate(Mode.REGULAR, null);
                else dismiss();
            }));
        }
        if (model.canCloseGroup()) {
            String close = s(R.string.tabs_close_group);
            menu.add(Icon.CLOSE, close, true, () -> ask(s(R.string.tabs_confirm_group, title(group)), null, close, () -> {
                if (model.closeGroup(group.id()) && !model.closedLastTab()
                        && !activity.isFinishing() && !activity.isDestroyed()) navigate(Mode.REGULAR, null);
                else dismiss();
            }));
        }
        menu.show();
    }

    private void edit(Group group) {
        String automatic = countLabel(group == null ? 1 : group.size());
        TabGroupColors.Editor editor = colors().editor(ctx, group == null ? automatic : title(group),
                group == null ? colors().suggest(model.groups()) : group.color());
        ask(s(group == null ? R.string.tabs_new_group : R.string.tabs_edit_group), editor, s(R.string.done), () -> {
            String name = editor.title();
            if (name.equals(automatic)) name = "";
            if (group == null) navigate(Mode.REGULAR, model.createGroup(name, editor.selected()));
            else {
                model.update(group.id(), name, editor.selected());
                render(true);
            }
        });
    }

    private void ask(String title, TabGroupColors.Editor editor, String action, Action accept) {
        if (prompt != null) {
            Dialog old = prompt;
            prompt = null;
            if (old.isShowing()) old.dismiss();
        }
        EditText field = editor == null ? null : editor.name;
        Context dialogCtx = mode == Mode.PRIVATE ? NativeUi.incognitoSettingsContext(activity) : ctx;
        Dialog dialog = new Dialog(dialogCtx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(title);
        if (mode == Mode.PRIVATE) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout box = NativeUi.dialogContainer(dialogCtx);
        box.addView(NativeUi.dialogTitle(dialogCtx, title, false));
        if (editor != null) box.addView(editor, new LinearLayout.LayoutParams(-1, -2, 1));
        NativeUi ui = new NativeUi();
        LinearLayout actions = NativeUi.dialogActions(dialogCtx, true);
        Button cancel = ui.button(dialogCtx);
        cancel.setText(s(R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel);
        Button ok = field == null ? ui.dangerButton(dialogCtx) : ui.button(dialogCtx, true);
        ok.setText(action);
        ok.setOnClickListener(v -> {
            if (editor != null && editor.title().isEmpty()) {
                field.setError(s(R.string.tabs_group_name_required));
                field.requestFocus();
                return;
            }
            dialog.dismiss();
            runAction(accept);
        });
        actions.addView(ok);
        if (field != null) field.setOnEditorActionListener((v, id, event) -> {
            if (dialog.isShowing()) ok.performClick();
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(20);
        box.addView(actions, lp);
        dialog.setOnDismissListener(d -> { if (prompt == dialog) prompt = null; });
        if (NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_COMPACT)) {
            prompt = dialog;
            if (field != null) {
                field.requestFocus();
                field.selectAll();
                field.post(() -> {
                    if (dialog.isShowing()) {
                        var imm = ctx.getSystemService(InputMethodManager.class);
                        if (imm != null) imm.showSoftInput(field, 0);
                    }
                });
            }
        }
    }

    static void bindTabIcon(ImageView view, BrowserTabs.Page page, boolean active, int accent, int secondary) {
        if (!page.isNewTab() && page.icon() != null && !page.icon().isRecycled()) {
            view.clearColorFilter();
            view.setImageBitmap(page.icon());
            return;
        }
        Icon icon = page.isNewTab() ? Icon.NEW_TAB : Icon.GLOBE;
        view.setImageDrawable(new ChromeUiIcon(view.getContext(), icon, 24));
        view.setColorFilter(active && page.isNewTab() ? accent : secondary, PorterDuff.Mode.SRC_IN);
    }

    private final class Rows extends BaseAdapter {
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return cardGrid ? 0 : 1; }
        @Override public int getCount() { return cardGrid ? (items.size() + 1) / 2 : items.size(); }
        @Override public Object getItem(int position) { return items.get(cardGrid ? position * 2 : position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            if (cardGrid) {
                PairRow pair = recycled instanceof PairRow existing ? existing : new PairRow();
                int idx = position * 2;
                pair.first.bind(items.get(idx), true);
                if (idx + 1 < items.size()) {
                    pair.second.setVisibility(View.VISIBLE);
                    pair.second.bind(items.get(idx + 1), true);
                } else {
                    pair.second.setVisibility(View.INVISIBLE);
                }
                return pair;
            }
            CardSlot row = recycled instanceof CardSlot existing ? existing : new CardSlot(false);
            row.bind(items.get(position), false);
            return row;
        }
    }

    private final class PairRow extends LinearLayout {
        final CardSlot first = new CardSlot(true);
        final CardSlot second = new CardSlot(true);

        PairRow() {
            super(ctx);
            setOrientation(HORIZONTAL);
            setBaselineAligned(false);
            addView(first, new LayoutParams(0, -1, 1));
            LayoutParams secondLp = new LayoutParams(0, -1, 1);
            secondLp.setMarginStart(dp(7));
            addView(second, secondLp);
        }
    }

    private final class CardSlot extends LinearLayout {
        final View activeBar = new View(ctx);
        final FrameLayout emblemBox = new FrameLayout(ctx);
        final ImageView favicon = new ImageView(ctx);
        final LinearLayout mosaic = new LinearLayout(ctx);
        final ImageView[] mosaicCells = new ImageView[4];
        final TextView name = text(12.5f, primary);
        final LinearLayout subRow = new LinearLayout(ctx);
        final View subDot = new View(ctx);
        final TextView detail = text(10.5f, secondary);
        final TextView countBadge = text(10.5f, Color.WHITE);
        final ImageView end = new ImageView(ctx);
        final LinearLayout main = new LinearLayout(ctx);

        CardSlot(boolean compact) {
            super(ctx);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(compact ? 60 : 52));
            setClipToOutline(true);

            main.setGravity(Gravity.CENTER_VERTICAL);
            main.setPaddingRelative(dp(compact ? 10 : 12), dp(compact ? 8 : 7), dp(compact ? 2 : 4), dp(compact ? 8 : 7));

            activeBar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams barLp = new LayoutParams(dp(3), dp(20));
            barLp.setMarginEnd(dp(7));
            main.addView(activeBar, barLp);

            int embSize = dp(compact ? 28 : 30);
            emblemBox.setClipToOutline(true);
            emblemBox.addView(favicon, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
            main.addView(emblemBox, new LayoutParams(embSize, embSize));

            // 2x2 favicon mosaic for tab groups
            mosaic.setOrientation(VERTICAL);
            mosaic.setPadding(dp(2), dp(2), dp(2), dp(2));
            int cellSize = dp(11);
            for (int r = 0; r < 2; r++) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(HORIZONTAL);
                for (int c = 0; c < 2; c++) {
                    ImageView cell = new ImageView(ctx);
                    cell.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    cell.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    cell.setClipToOutline(true);
                    LayoutParams cLp = new LayoutParams(cellSize, cellSize);
                    if (c == 1) cLp.setMarginStart(dp(2));
                    row.addView(cell, cLp);
                    mosaicCells[r * 2 + c] = cell;
                }
                LayoutParams rLp = new LayoutParams(-2, -2);
                if (r == 1) rLp.topMargin = dp(2);
                mosaic.addView(row, rLp);
            }
            int mosaicSize = dp(30);
            main.addView(mosaic, new LayoutParams(mosaicSize, mosaicSize));

            LinearLayout labels = new LinearLayout(ctx);
            labels.setOrientation(VERTICAL);
            labels.setPaddingRelative(dp(compact ? 8 : 10), 0, dp(2), 0);
            name.setTypeface(mediumTypeface());
            labels.addView(name, -1, -2);

            subRow.setGravity(Gravity.CENTER_VERTICAL);
            subDot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams sdLp = new LayoutParams(dp(5), dp(5));
            sdLp.setMarginEnd(dp(4));
            subRow.addView(subDot, sdLp);
            subRow.addView(detail, -1, -2);
            LayoutParams subLp = new LayoutParams(-1, -2);
            subLp.topMargin = dp(2);
            labels.addView(subRow, subLp);
            main.addView(labels, new LayoutParams(0, -2, 1));

            countBadge.setMinWidth(dp(20));
            countBadge.setGravity(Gravity.CENTER);
            countBadge.setPaddingRelative(dp(6), 0, dp(6), 0);
            countBadge.setTypeface(mediumTypeface());
            countBadge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams badgeLp = new LayoutParams(-2, dp(20));
            badgeLp.setMarginEnd(dp(compact ? 6 : 2));
            main.addView(countBadge, badgeLp);
            addView(main, new LayoutParams(0, -1, 1));

            int endSize = dp(compact ? 28 : 38);
            end.setScaleType(ImageView.ScaleType.CENTER);
            NativeUi.selectable(end, endSize / 2);
            NativeUi.pressable(end, 0.88f);
            LayoutParams endLp = new LayoutParams(endSize, endSize);
            endLp.setMarginEnd(dp(compact ? 2 : 0));
            addView(end, endLp);
            NativeUi.pressable(main, 0.97f);
        }

        void bind(Object item, boolean compact) {
            boolean secret = mode == Mode.PRIVATE;
            boolean dark = secret || NativeUi.dark(ctx);
            int radius = compact ? 16 : 15;
            NativeUi.selectable(main, radius);
            if (item instanceof Group g) {
                int groupColor = color(g);
                int fill = compositeOver((groupColor & 0x00FFFFFF) | ((dark ? 0x36 : 0x1F) << 24), cardSurface);
                setBackground(roundedStroke(fill, hairline, 1, radius));
                activeBar.setVisibility(GONE);
                emblemBox.setVisibility(GONE);
                subRow.setVisibility(VISIBLE);
                subDot.setVisibility(GONE);
                mosaic.setBackground(NativeUi.shape(ctx, dark ? 0x44000000 : 0x8FFFFFFF, 9));
                mosaic.setVisibility(VISIBLE);
                bindMosaic(g, groupColor);

                main.setSelected(false);
                main.setPaddingRelative(dp(compact ? 9 : 12), dp(compact ? 8 : 7), dp(compact ? 2 : 4), dp(compact ? 8 : 7));
                name.setText(title(g));
                name.setTextColor(primary);
                name.setTypeface(mediumTypeface());
                detail.setText(countLabel(g.size()));
                detail.setTextColor(secondary);
                detail.setVisibility(VISIBLE);

                countBadge.setText(String.format(locale(), "%d", g.size()));
                countBadge.setBackground(NativeUi.shape(ctx, groupColor, 10));
                countBadge.setTextColor(Color.luminance(groupColor) > .179f ? 0xFF1F1F1F : Color.WHITE);
                countBadge.setVisibility(VISIBLE);

                main.setOnClickListener(v -> runAction(() -> navigate(Mode.REGULAR, g.id())));
                main.setOnLongClickListener(v -> { options(v, g); return true; });
                if (compact) {
                    end.setVisibility(GONE);
                } else {
                    end.setVisibility(VISIBLE);
                    end.setColorFilter(secondary);
                    end.setImageDrawable(new ChromeUiIcon(ctx, Icon.MORE, 18));
                    end.setContentDescription(s(R.string.tabs_options, title(g)));
                    end.setOnClickListener(v -> options(v, g));
                }
                return;
            }

            Tab tab = (Tab) item;
            boolean active = tab.selected();
            BrowserTabs.Page page;
            try { page = model.page(tab); }
            catch (Exception | LinkageError ignored) { page = new BrowserTabs.Page(s(R.string.unavailable), "", null); }
            boolean ntp = page.isNewTab();
            int ambient = ntp ? 0 : cachedAmbient(page.icon());
            int cardColor = !compact && active
                    ? selected
                    : cardSurfaceTint(ambient, active ? selected : cardSurface, dark, secret);
            setBackground(compact && active
                    ? roundedStroke(cardColor, accent, 2, radius)
                    : roundedStroke(cardColor, active && !compact ? Color.TRANSPARENT : hairline, active && !compact ? 0 : 1, radius));

            mosaic.setVisibility(GONE);
            countBadge.setVisibility(GONE);
            activeBar.setBackground(NativeUi.shape(ctx, accent, 2));
            activeBar.setVisibility(!compact && active ? VISIBLE : GONE);
            subDot.setBackground(NativeUi.shape(ctx, accent, 3));
            subDot.setVisibility(compact && active ? VISIBLE : GONE);

            emblemBox.setVisibility(VISIBLE);
            emblemBox.setBackground(NativeUi.shape(ctx, dark ? 0x1AFFFFFF : 0x10000000, 9));
            bindTabIcon(favicon, page, active, accent, secondary);

            main.setSelected(active);
            main.setPaddingRelative(dp(!compact && active ? 6 : compact ? 9 : 12),
                    dp(compact ? 8 : 7), dp(compact ? 2 : 4), dp(compact ? 8 : 7));
            String displayTitle = ntp || TextUtils.isEmpty(page.title())
                    ? s(secret ? R.string.tabs_new_private : R.string.tabs_new) : page.title();
            name.setText(displayTitle);
            name.setTextColor(!compact && active ? selectedText : primary);
            name.setTypeface(active ? mediumTypeface() : Typeface.DEFAULT);

            String domain = ntp ? "" : page.domain();
            String detailText = TextUtils.isEmpty(domain) && ntp ? "Chrome" : domain;
            boolean hasDetail = !TextUtils.isEmpty(detailText);
            detail.setText(detailText);
            detail.setTextColor(!compact && active ? selectedText : secondary);
            detail.setVisibility(hasDetail ? VISIBLE : GONE);
            subRow.setVisibility(hasDetail ? VISIBLE : GONE);
            subDot.setVisibility(compact && active && hasDetail ? VISIBLE : GONE);

            main.setOnClickListener(v -> runAction(() -> { model.select(tab); dismiss(); }));
            main.setOnLongClickListener(null);
            main.setLongClickable(false);
            end.setVisibility(VISIBLE);
            end.setColorFilter(!compact && active ? selectedText : secondary);
            end.setImageDrawable(new ChromeUiIcon(ctx, Icon.CLOSE, compact ? 14 : 18));
            end.setContentDescription(s(R.string.tabs_close, displayTitle));
            end.setOnClickListener(v -> runAction(() -> close(tab)));
        }

        private void bindMosaic(Group g, int groupColor) {
            List<Tab> members = model == null ? List.of() : model.tabs(g.id());
            for (int i = 0; i < 4; i++) {
                ImageView cell = mosaicCells[i];
                if (i >= members.size()) {
                    cell.setImageDrawable(null);
                    cell.setBackground(null);
                    cell.setVisibility(INVISIBLE);
                    continue;
                }
                cell.setVisibility(VISIBLE);
                Bitmap bmp = null;
                try {
                    BrowserTabs.Page p = model.page(members.get(i));
                    if (!p.isNewTab() && p.icon() != null && !p.icon().isRecycled()) bmp = p.icon();
                } catch (Exception | LinkageError ignored) {}
                if (bmp != null) {
                    cell.clearColorFilter();
                    cell.setBackground(NativeUi.shape(ctx, Color.TRANSPARENT, 3));
                    cell.setImageBitmap(bmp);
                } else {
                    cell.setImageDrawable(null);
                    int tint = compositeOver((groupColor & 0x00FFFFFF) | 0x99000000, cardSurface);
                    cell.setBackground(NativeUi.shape(ctx, tint, 3));
                }
            }
        }
    }
}
