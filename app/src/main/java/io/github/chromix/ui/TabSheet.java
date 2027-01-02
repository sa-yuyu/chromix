// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.InsetDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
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
import java.util.WeakHashMap;

/** Independent tab switcher. Only the rows scroll, and group navigation stays in this window. */
final class TabSheet extends Dialog {
    private static WeakReference<TabSheet> current = new WeakReference<>(null);
    private static final int MIN_LIST_HEIGHT = 142;
    private static final WeakHashMap<Activity, TabSheetPosition> positions = new WeakHashMap<>();
    private interface Action { void run() throws Exception; }

    private final Activity activity;
    private final Context ctx;
    private final Resources strings;
    private TabGroupColors colors;
    private final Runnable nativeTabs;
    private final NativeUi material;
    private final LinearLayout card;
    private final LinearLayout header;
    private final FrameLayout actions, content;
    private final TabList rows;
    private final TextView empty;
    private final Rows adapter = new Rows();
    private int primary, secondary, accent, selected, pill, panel, chip;
    private final android.graphics.drawable.GradientDrawable surface;
    private final View handle;
    private Dialog prompt;
    private Mode mode;
    private Sort sort = Sort.ORIGINAL;
    private Object inside;
    private BrowserTabs model;
    private final List<Group> groups = new ArrayList<>();
    private final List<Tab> tabs = new ArrayList<>();

    static boolean open(Activity owner, NativeUi material, LinearLayout bar, Runnable nativeTabs) {
        try {
            dismissIfActivity(owner);
            TabSheet sheet = new TabSheet(owner, material, bar, nativeTabs);
            sheet.render(false, positions.get(owner));
            if (!NativeUi.showDialog(owner, sheet)) return false;
            current = new WeakReference<>(sheet);
            sheet.getWindow().setLayout(-1, -2);
            if (ValueAnimator.areAnimatorsEnabled()) {
                sheet.card.setTranslationY(sheet.dp(24));
                sheet.card.setAlpha(.65f);
                sheet.card.animate().translationY(0).alpha(1).setDuration(170).start();
            }
            return true;
        } catch (Exception | LinkageError unsupported) {
            return false;
        }
    }

    static void dismissIfActivity(Activity activity) {
        TabSheet sheet = current.get();
        if (sheet != null && sheet.activity == activity) sheet.dismiss();
    }

    static void reset() {
        TabSheet sheet = current.get();
        if (sheet != null) sheet.dismiss();
        positions.clear();
    }

    static void forget(Activity activity) {
        dismissIfActivity(activity);
        positions.remove(activity);
    }

    private TabSheet(Activity owner, NativeUi material, LinearLayout bar, Runnable nativeTabs) throws Exception {
        super(NativeUi.settingsContext(owner));
        activity = owner;
        this.nativeTabs = nativeTabs;
        this.material = material;
        ctx = NativeUi.settingsContext(owner);
        strings = ModuleStrings.forHost(owner);
        TabSheetPosition start = positions.get(owner);
        if (start == null) {
            Object active = ChromeHost.activeTab(owner);
            boolean incognito = active != null && ChromeHost.incognito(active);
            Object group = active == null || incognito ? null : HostReflection.callMethod(active, "getTabGroupId");
            start = TabSheetPosition.initial(incognito, group);
        }
        mode = start.mode();
        inside = start.group();
        sort = start.sort();

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setTitle(s(R.string.bottom_bar_action_tab_switcher));
        setCanceledOnTouchOutside(true);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM);
        window.setDimAmount(.38f);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setWindowAnimations(0);
        window.setElevation(0);
        window.getDecorView().setPadding(0, 0, 0, 0);

        card = new TabSheetSwipe(ctx) {
            @Override boolean canStart(float y) {
                return y >= header.getTop() && y < actions.getTop();
            }

            @Override void drag(float dx) {
                if (inside != null) return;
                int step = dx < 0 ? 1 : -1;
                boolean edge = mode.adjacent(step, rtl()) == mode;
                content.animate().cancel();
                content.setTranslationX(dx * (edge ? .055f : .22f));
            }

            private boolean rtl() {
                return getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            }

            @Override void finish(int step) {
                if (inside == null) switchPage(mode.adjacent(step, rtl()));
            }

            @Override protected void onMeasure(int width, int height) {
                int available = activity.getWindow().getDecorView().getHeight();
                int cap = (int) (available * .68f);
                if (cap > 0) height = MeasureSpec.makeMeasureSpec(Math.min(cap, MeasureSpec.getSize(height)),
                        MeasureSpec.AT_MOST);
                super.onMeasure(width, height);
            }
        };
        surface = NativeUi.shape(ctx, NativeUi.panelSurface(ctx), 0);
        float r = dp(24);
        surface.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
        card.setBackground(surface);
        FrameLayout drag = new FrameLayout(ctx);
        handle = new View(ctx);
        drag.addView(handle, new FrameLayout.LayoutParams(dp(34), dp(4), Gravity.CENTER));
        drag.setContentDescription(s(R.string.drag_down_to_close));
        drag.setOnClickListener(v -> dismiss());
        BottomBarMenuSheet.attachDragDismiss(ctx, drag, card, this);
        card.addView(drag, -1, dp(24));
        header = new LinearLayout(ctx);
        header.setGravity(Gravity.CENTER);
        header.setPadding(dp(20), 0, dp(20), dp(6));
        header.setMinimumHeight(dp(54));
        card.addView(header, -1, -2);
        rows = new TabList(ctx);
        rows.setDivider(null);
        rows.setSelector(new ColorDrawable(Color.TRANSPARENT));
        rows.setAdapter(adapter);
        rows.setItemsCanFocus(true);
        content = new FrameLayout(ctx);
        content.setMinimumHeight(dp(MIN_LIST_HEIGHT));
        content.addView(rows, -1, -1);
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(-1, -2, 1);
        listParams.setMargins(dp(10), 0, dp(10), 0);
        card.addView(content, listParams);
        actions = BottomBarMenuSheet.tabActions(ctx, bar);
        card.addView(actions, -1, dp(56));
        empty = text(14, secondary);
        empty.setGravity(Gravity.CENTER);
        content.addView(empty, -1, -1);
        rows.setEmptyView(empty);
        setContentView(card);
    }

    @Override public void dismiss() {
        if (prompt != null) prompt.dismiss();
        if (current.get() == this) {
            current.clear();
            if (model != null && !activity.isDestroyed()) {
                int first = rows.getFirstVisiblePosition();
                int top = rows.getChildCount() == 0 ? 0 : rows.getChildAt(0).getTop() - rows.getListPaddingTop();
                positions.put(activity, new TabSheetPosition(mode, inside, sort, first, top));
            } else {
                positions.remove(activity);
            }
        }
        super.dismiss();
    }

    @Override public void onBackPressed() {
        if (inside == null) super.onBackPressed();
        else runAction(() -> navigate(Mode.GROUPS, null));
    }

    private int dp(int n) { return NativeUi.dp(ctx, n); }
    private String s(int id, Object... args) { return strings.getString(id, args); }
    private boolean folders() { return mode == Mode.GROUPS && inside == null; }
    private String countLabel(int count) { return strings.getQuantityString(R.plurals.tabs_count, count, count); }
    private String title(Group g) { return TextUtils.isEmpty(g.title()) ? countLabel(g.size()) : g.title(); }
    private TabGroupColors colors() {
        if (colors == null) colors = new TabGroupColors(activity);
        return colors;
    }
    private int color(Group g) { return colors().color(g.color()); }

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
        content.animate().cancel();
        content.setAlpha(1f);
        if (next != mode) {
            runAction(() -> navigate(next, null));
            if (!isShowing()) return;
            content.setTranslationX(direction * dp(40));
            content.setAlpha(.55f);
        }
        if (ValueAnimator.areAnimatorsEnabled()) {
            content.animate().translationX(0).alpha(1).setDuration(155).start();
        } else {
            content.setTranslationX(0);
            content.setAlpha(1);
        }
    }

    private void navigate(Mode next, Object id) throws Exception {
        mode = next;
        inside = id;
        render(false);
    }

    private void applyColors(boolean secret) {
        boolean inverse = secret && !NativeUi.dark(ctx);
        primary = inverse ? NativeUi.inverseOnSurface(ctx) : NativeUi.color(ctx, android.R.attr.textColorPrimary);
        secondary = inverse ? (primary & 0xffffff) | 0xc0000000 : NativeUi.color(ctx, android.R.attr.textColorSecondary);
        accent = inverse ? NativeUi.inversePrimary(ctx) : NativeUi.accent(ctx);
        panel = inverse ? NativeUi.inverseSurface(ctx) : NativeUi.panelSurface(ctx);
        selected = inverse ? (accent & 0xffffff) | 0x38000000 : NativeUi.secondaryContainer(ctx);
        pill = inverse ? (primary & 0xffffff) | 0x19000000 : NativeUi.surfaceHighest(ctx);
        chip = secret || NativeUi.dark(ctx) ? (primary & 0xffffff) | 0x29000000 : NativeUi.groupSurface(ctx);
        surface.setColor(panel);
        handle.setBackground(NativeUi.shape(ctx, (secondary & 0xffffff) | 0x66000000, 2));
    }

    private void render(boolean keep) throws Exception {
        render(keep, null);
    }

    private void render(boolean keep, TabSheetPosition saved) throws Exception {
        int first = rows.getFirstVisiblePosition();
        int top = rows.getChildCount() == 0 ? 0 : rows.getChildAt(0).getTop();
        boolean secret = mode == Mode.PRIVATE;
        applyColors(secret);
        if (secret) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        boolean locked = secret && !BrowserTabs.unlocked(activity);
        model = locked ? null : new BrowserTabs(activity, secret);
        tabs.clear();
        groups.clear();
        int selectedIndex = ListView.INVALID_POSITION;
        if (!locked) {
            if (inside != null && model.group(inside) == null) inside = null;
            if (folders()) {
                groups.addAll(model.groups());
                if (sort == Sort.NAME) groups.sort(Comparator.comparing(this::title, Collator.getInstance(ModuleStrings.locale(ctx))));
                if (sort == Sort.COUNT) groups.sort(Comparator.comparingInt(Group::size).reversed());
            } else {
                for (Tab tab : model.tabs(inside)) {
                    if (tab.selected()) selectedIndex = tabs.size();
                    tabs.add(tab);
                }
            }
        }
        header.removeAllViews();
        Group group = inside == null ? null : model.group(inside);
        if (group == null) {
            segments();
        } else {
            View dot = new View(ctx);
            dot.setBackground(NativeUi.shape(ctx, color(group), 5));
            header.addView(dot, dp(10), dp(10));
            TextView name = text(16, primary);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setPaddingRelative(dp(8), 0, 0, 0);
            name.setText(title(group));
            name.setAccessibilityHeading(true);
            header.addView(name, -2, -2);
        }
        renderActions(group, locked);
        empty.setText(s(locked ? R.string.tabs_locked : folders() ? R.string.tabs_empty_groups
                : secret ? R.string.tabs_empty_private : R.string.tabs_empty));
        empty.setTextColor(locked ? accent : secondary);
        empty.setOnClickListener(locked && nativeTabs != null ? v -> openNative() : null);
        empty.setClickable(locked && nativeTabs != null);
        adapter.notifyDataSetChanged();
        if (keep) {
            rows.setSelectionFromTop(Math.min(first, Math.max(0, adapter.getCount() - 1)), top);
        } else {
            rows.openAt(selectedIndex, locked ? null : saved, inside != null);
        }
    }

    static final class TabList extends ListView {
        private int pending = INVALID_POSITION;

        TabList(Context context) { super(context); }

        void openAt(int selectedIndex, TabSheetPosition saved, boolean insideGroup) {
            pending = selectedIndex;
            if (pending != INVALID_POSITION) {
                requestLayout();
            } else if (saved != null) {
                TabSheetPosition restored = saved.restore(insideGroup, getCount());
                setSelectionFromTop(restored.first(), restored.offset());
            } else {
                setSelection(0);
            }
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            // Only the first layout knows the sheet's available height. Let ListView
            // clamp at either end and leave subsequent scrolls and row edits alone.
            if (pending != INVALID_POSITION) {
                int space = bottom - top - getListPaddingTop() - getListPaddingBottom();
                int offset = Math.max(0, (space - NativeUi.dp(getContext(), UiMetrics.ROW_HEIGHT)) / 2);
                setSelectionFromTop(pending, offset);
                pending = INVALID_POSITION;
            }
            super.onLayout(changed, left, top, right, bottom);
        }
    }

    private TextView text(int size, int tint) {
        TextView label = new TextView(ctx);
        label.setTextSize(size);
        label.setTextColor(tint);
        label.setSingleLine();
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }

    private void segments() {
        // InsetDrawable supplies implicit padding. Keep the visual insets separate
        // from the three equal 48dp touch targets so neither end touches the track.
        LinearLayout strip = new LinearLayout(ctx) {
            @Override protected void onMeasure(int width, int height) {
                int size = Math.min(dp(276), MeasureSpec.getSize(width));
                super.onMeasure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), height);
            }
        };
        strip.setBackground(new InsetDrawable(NativeUi.shape(ctx, pill, 22), 0, dp(2), 0, dp(2)));
        strip.setPadding(dp(3), 0, dp(3), 0);
        for (Mode next : Mode.values()) {
            boolean active = next == mode;
            TextView item = text(14, active ? accent : secondary);
            item.setText(s(switch (next) {
                case PRIVATE -> R.string.tabs_private;
                case REGULAR -> R.string.tabs_regular;
                case GROUPS -> R.string.tabs_groups;
            }));
            item.setGravity(Gravity.CENTER);
            item.setSelected(active);
            item.setMinHeight(dp(48));
            item.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            if (active) {
                item.setTypeface(Typeface.DEFAULT_BOLD);
                item.setBackground(new InsetDrawable(NativeUi.shape(ctx, chip, 19), 0, dp(5), 0, dp(5)));
            }
            item.setPadding(0, 0, 0, 0);
            item.setIncludeFontPadding(false);
            NativeUi.selectable(item, 19);
            item.setForeground(new InsetDrawable(item.getForeground(), 0, dp(5), 0, dp(5)));
            item.setOnClickListener(v -> switchPage(next));
            strip.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
        }
        header.addView(strip, -2, dp(48));
    }

    private void renderActions(Group group, boolean locked) {
        actions.removeAllViews();
        boolean grouped = group != null;
        int add = grouped ? R.string.tabs_new_in_group : folders() ? R.string.tabs_new_group
                : mode == Mode.PRIVATE ? R.string.tabs_new_private : R.string.tabs_new;
        action(grouped ? Icon.BACK : Icon.EXPAND, s(grouped ? R.string.tabs_back_groups : R.string.tabs_dismiss),
                v -> onBackPressed(), true);
        action(Icon.ADD, s(add), v -> runAction(this::add), !locked);
        if (grouped) {
            action(Icon.MORE, s(R.string.tabs_options, title(group)), v -> options(v, group), true);
        } else if (folders()) {
            action(Icon.MORE, s(R.string.tabs_group_actions), this::groupMenu, true);
        } else {
            action(Icon.MORE, s(R.string.tabs_more), this::tabMenu,
                    mode == Mode.REGULAR || !tabs.isEmpty());
        }
    }

    private void action(Icon glyph, String label, View.OnClickListener click, boolean enabled) {
        ImageView button = new ImageView(ctx);
        boolean add = glyph == Icon.ADD;
        button.setImageDrawable(new ChromeUiIcon(ctx, glyph, add ? 28 : 24));
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setColorFilter(add ? accent : primary);
        if (add) button.setBackground(NativeUi.shape(ctx, selected, 24));
        button.setContentDescription(label);
        button.setTooltipText(label);
        NativeUi.selectable(button, 24);
        button.setOnClickListener(click);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : .45f);
        FrameLayout slot = new FrameLayout(ctx);
        slot.addView(button, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        actions.addView(slot);
    }

    private void openNative() {
        dismiss();
        nativeTabs.run();
    }

    private void tabMenu(View anchor) {
        AnchoredMenu menu = new AnchoredMenu(anchor);
        if (mode == Mode.REGULAR) {
            menu.add(Icon.HISTORY, s(R.string.bottom_menu_label_recent_tabs), false, () -> runAction(() -> {
                model.recentTabs();
                dismiss();
            }));
        }
        if (!tabs.isEmpty()) menu.add(Icon.DELETE, s(R.string.tabs_close_all), true, this::closeAll);
        menu.show();
    }

    private void add() throws Exception {
        if (folders()) { edit(null); return; }
        if (inside != null) model.addToGroup(inside);
        else model.add();
        dismiss();
    }

    private void closeAll() {
        int confirm = mode == Mode.PRIVATE ? R.plurals.tabs_confirm_private : R.plurals.tabs_confirm_regular;
        ask(strings.getQuantityString(confirm, tabs.size(), tabs.size()), null, s(R.string.tabs_close_all), () -> close(null));
    }

    private void close(Tab tab) throws Exception {
        if (!model.close(tab) || (tab == null && mode == Mode.REGULAR)) dismiss();
        else render(tab != null);
    }

    private void options(View anchor, Group group) {
        AnchoredMenu menu = new AnchoredMenu(anchor);
        menu.add(Icon.EDIT, s(R.string.tabs_edit_group), false, () -> edit(group));
        menu.add(Icon.FOLDER, s(R.string.tabs_ungroup), true, () -> runAction(() -> {
            // Chrome supplies its own confirmation, including shared-group protections.
            if (model.ungroup(group.id())) navigate(Mode.GROUPS, null);
            else dismiss();
        }));
        if (model.canCloseGroup()) {
            String close = s(R.string.tabs_close_group);
            menu.add(Icon.CLOSE, close, true, () -> ask(s(R.string.tabs_confirm_group, title(group)), null, close, () -> {
                if (model.closeGroup(group.id())) navigate(Mode.GROUPS, null);
                else dismiss();
            }));
        }
        menu.show();
    }

    private void groupMenu(View anchor) {
        AnchoredMenu menu = new AnchoredMenu(anchor);
        menu.add(Icon.SORT, s(R.string.tabs_by_name), false, () -> runAction(() -> {
            sort = Sort.NAME;
            render(false);
        }));
        menu.add(Icon.TAB_SWITCHER, s(R.string.tabs_by_count), false, () -> runAction(() -> {
            sort = Sort.COUNT;
            render(false);
        }));
        if (model.canCloseAllGroups()) {
            String close = s(R.string.tabs_close_all_groups);
            menu.add(Icon.CLOSE, close, true, () -> {
                int count = groups.size();
                String question = strings.getQuantityString(R.plurals.tabs_confirm_all_groups, count, count);
                ask(question, null, close, () -> {
                    if (model.closeAllGroups()) render(false);
                    else dismiss();
                });
            });
        }
        menu.show();
    }

    private void edit(Group group) {
        String automatic = countLabel(group == null ? 1 : group.size());
        TabGroupColors.Editor editor = colors().editor(ctx, group == null ? automatic : title(group),
                group == null ? colors().suggest(model.groups()) : group.color());
        ask(s(group == null ? R.string.tabs_new_group : R.string.tabs_edit_group), editor, s(R.string.done), () -> {
            // Chrome represents the automatic, localized tab count with an unset title.
            String name = editor.title();
            if (name.equals(automatic)) name = "";
            if (group == null) navigate(Mode.GROUPS, model.createGroup(name, editor.selected()));
            else {
                model.update(group.id(), name, editor.selected());
                render(true);
            }
        });
    }

    private void ask(String title, TabGroupColors.Editor editor, String action, Action accept) {
        EditText field = editor == null ? null : editor.name;
        Dialog dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(title);
        if (mode == Mode.PRIVATE) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogTitle(ctx, title, false));
        if (editor != null) box.addView(editor, new LinearLayout.LayoutParams(-1, -2, 1));
        LinearLayout actions = NativeUi.dialogActions(ctx, true);
        Button cancel = material.button(ctx);
        cancel.setText(s(R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel);
        Button ok = field == null ? material.dangerButton(ctx) : material.button(ctx, true);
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
        prompt = dialog;
        dialog.setOnDismissListener(d -> { if (prompt == dialog) prompt = null; });
        if (NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_COMPACT) && field != null) {
            field.requestFocus();
            field.selectAll();
            field.post(() -> {
                if (dialog.isShowing()) ctx.getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .showSoftInput(field, 0);
            });
        }
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return folders() ? groups.size() : tabs.size(); }
        @Override public Object getItem(int position) { return folders() ? groups.get(position) : tabs.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row row = recycled instanceof Row existing ? existing : new Row();
            row.bind(getItem(position));
            return row;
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

    private final class Row extends LinearLayout {
        final ImageView favicon = new ImageView(ctx);
        final View dot = new View(ctx);
        final TextView name = text(UiMetrics.ROW_TITLE, primary);
        final TextView detail = text(UiMetrics.CAPTION, secondary);
        final ImageView end = new ImageView(ctx);
        final LinearLayout main = new LinearLayout(ctx);

        Row() {
            super(ctx);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(UiMetrics.ROW_HEIGHT));
            main.setGravity(Gravity.CENTER_VERTICAL);
            main.setPaddingRelative(dp(12), dp(7), 0, dp(7));
            FrameLayout mark = new FrameLayout(ctx);
            mark.addView(favicon, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
            mark.addView(dot, new FrameLayout.LayoutParams(dp(12), dp(12), Gravity.END | Gravity.BOTTOM));
            main.addView(mark, dp(32), dp(32));
            LinearLayout labels = new LinearLayout(ctx);
            labels.setOrientation(VERTICAL);
            labels.setPaddingRelative(dp(11), 0, 0, 0);
            labels.addView(name, -1, -2);
            labels.addView(detail, -1, -2);
            main.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            NativeUi.selectable(main, 16);
            addView(main, new LinearLayout.LayoutParams(0, -1, 1));
            end.setScaleType(ImageView.ScaleType.CENTER);
            end.setColorFilter(secondary);
            NativeUi.selectable(end, 24);
            addView(end, dp(48), dp(48));
        }

        void bind(Object item) {
            boolean active = item instanceof Tab t && t.selected();
            main.setSelected(active);
            setBackground(active ? NativeUi.shape(ctx, selected, 16) : null);
            name.setTextColor(active ? accent : primary);
            detail.setTextColor(secondary);
            end.setColorFilter(secondary);
            name.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            dot.setVisibility(GONE);
            if (item instanceof Group g) {
                name.setText(title(g));
                detail.setText(countLabel(g.size()));
                detail.setVisibility(TextUtils.equals(name.getText(), detail.getText()) ? GONE : VISIBLE);
                favicon.setImageDrawable(new ChromeUiIcon(ctx, Icon.FOLDER, 24));
                favicon.setColorFilter(color(g));
                main.setOnClickListener(v -> runAction(() -> navigate(Mode.GROUPS, g.id())));
                end.setContentDescription(s(R.string.tabs_options, title(g)));
                end.setImageDrawable(new ChromeUiIcon(ctx, Icon.MORE));
                end.setOnClickListener(v -> options(v, g));
                return;
            }
            Tab tab = (Tab) item;
            BrowserTabs.Page page;
            try { page = model.page(tab); }
            catch (Exception | LinkageError ignored) { page = new BrowserTabs.Page(s(R.string.unavailable), "", null); }
            boolean ntp = page.isNewTab();
            name.setText(ntp || TextUtils.isEmpty(page.title())
                    ? s(mode == Mode.PRIVATE ? R.string.tabs_new_private : R.string.tabs_new) : page.title());
            detail.setText(ntp ? "" : page.domain());
            detail.setVisibility(TextUtils.isEmpty(detail.getText()) ? GONE : VISIBLE);
            bindTabIcon(favicon, page, active, accent, secondary);
            Group g = model.group(tab.group());
            if (g != null && inside == null) {
                var badge = NativeUi.shape(ctx, color(g), 6);
                badge.setStroke(dp(2), active ? selected : panel);
                dot.setBackground(badge);
                dot.setVisibility(VISIBLE);
            }
            main.setOnClickListener(v -> runAction(() -> { model.select(tab); dismiss(); }));
            end.setImageDrawable(new ChromeUiIcon(ctx, Icon.CLOSE));
            end.setContentDescription(s(R.string.tabs_close, name.getText()));
            end.setOnClickListener(v -> runAction(() -> close(tab)));
        }
    }
}
