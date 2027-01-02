// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import io.github.chromix.R;
import io.github.chromix.host.BrowserTabs.Group;
import io.github.chromix.host.ChromeHostResolver;
import java.util.List;

/** Chrome color IDs are stable, but the order in the picker depends on the installed build. */
final class TabGroupColors {
    private static final List<Integer> CLASSIC = List.of(0, 1, 2, 3, 4, 5, 6, 7, 8);
    private final int[] colors = {0xff80868b, 0xff4285f4, 0xffdb5549, 0xffeba42c,
            0xff26996b, 0xffdf649a, 0xff9954cf, 0xff17a6b3, 0xffef7937};
    private final int[] incognitoColors = colors.clone();
    private final List<Integer> order;
    private final String[] names;

    TabGroupColors(Context host) {
        names = ModuleStrings.forHost(host).getStringArray(R.array.tabs_group_colors);
        order = hostOrder();
        if (ChromeHostResolver.has("tabs_color_item")) {
            for (int id : order) {
                try {
                    colors[id] = (Integer) ChromeHostResolver.call("tabs_color_item", null, host, id, false);
                    incognitoColors[id] = (Integer) ChromeHostResolver.call("tabs_color_item", null, host, id, true);
                } catch (RuntimeException | LinkageError unavailable) { break; }
            }
        }
    }

    private static List<Integer> hostOrder() {
        try {
            if (!ChromeHostResolver.has("tabs_color_order")) return CLASSIC;
            Object ids = ChromeHostResolver.call("tabs_color_order", null);
            if (ids instanceof List<?> list && list.size() == CLASSIC.size() && list.containsAll(CLASSIC)) {
                return list.stream().map(Integer.class::cast).collect(java.util.stream.Collectors.toList());
            }
        } catch (RuntimeException | LinkageError ignored) { }
        return CLASSIC;
    }

    private int valid(int id) { return id >= 0 && id < colors.length ? id : 0; }
    int color(int id) { return color(id, false); }
    int color(int id, boolean incognito) { return (incognito ? incognitoColors : colors)[valid(id)]; }

    int suggest(List<Group> groups) {
        return leastUsed(order, groups);
    }

    static int leastUsed(List<Integer> order, List<Group> groups) {
        int[] counts = new int[order.size()];
        for (Group group : groups) {
            if (group.color() >= 0 && group.color() < counts.length) counts[group.color()]++;
        }
        int best = order.get(0);
        for (int id : order) if (counts[id] < counts[best]) best = id;
        return best;
    }

    Editor editor(Context context, String initial, int color) {
        return new Editor(context, initial, valid(color));
    }

    /** Shared draft for create/edit. The model is only touched by the positive action. */
    final class Editor extends ScrollView {
        final EditText name;
        private final FrameLayout[] choices = new FrameLayout[colors.length];
        private int selected;

        Editor(Context ctx, String initial, int color) {
            super(ctx);
            LinearLayout content = new LinearLayout(ctx);
            content.setOrientation(LinearLayout.VERTICAL);
            addView(content, -1, -2);
            name = new EditText(ctx);
            name.setSingleLine();
            name.setHint(ModuleStrings.string(ctx, R.string.tabs_group_name));
            name.setText(initial);
            name.setTextSize(UiMetrics.INPUT);
            name.setSelectAllOnFocus(true);
            name.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            content.addView(name, -1, -2);
            int target = NativeUi.dp(ctx, UiMetrics.CONTROL_HEIGHT);
            int inset = NativeUi.dp(ctx, 8);
            int size = NativeUi.dp(ctx, 32);
            for (int start : new int[]{0, 5}) {
                LinearLayout row = new LinearLayout(ctx);
                row.setGravity(Gravity.CENTER);
                row.setBaselineAligned(false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, target);
                if (start == 0) lp.topMargin = inset;
                content.addView(row, lp);
                for (int i = start; i < Math.min(start + 5, order.size()); i++) {
                    int id = order.get(i);
                    FrameLayout button = new FrameLayout(ctx);
                    button.setContentDescription(names[id]);
                    button.setTooltipText(names[id]);
                    NativeUi.selectable(button, 24);
                    button.setOnClickListener(v -> select(id));
                    ImageView swatch = new ImageView(ctx);
                    swatch.setBackground(NativeUi.shape(ctx, colors[id], 16));
                    swatch.setScaleType(ImageView.ScaleType.CENTER);
                    swatch.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                    swatch.setColorFilter(Color.luminance(colors[id]) > .179f ? Color.BLACK : Color.WHITE);
                    button.addView(swatch, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
                    choices[id] = button;
                    row.addView(button, new LinearLayout.LayoutParams(0, target, 1));
                }
                row.setWeightSum(5);
            }
            select(color);
        }

        private void select(int value) {
            selected = value;
            for (int id : order) {
                boolean checked = id == value;
                choices[id].setSelected(checked);
                ImageView swatch = (ImageView) choices[id].getChildAt(0);
                swatch.setImageDrawable(checked ? new ChromeUiIcon(getContext(), Icon.CHECK, 22) : null);
            }
        }

        String title() { return name.getText().toString().trim(); }
        int selected() { return selected; }
    }
}
