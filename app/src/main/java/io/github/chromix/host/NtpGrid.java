// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

/** The native manager snapshots capacity once. Keep UI and native settings fixed for this process. */
public final class NtpGrid {
    private static final String GRID = "ntp_grid";
    private static final String LIMIT = "ntp_limit";
    static final String TILE = "org.chromium.chrome.browser.suggestions.tile.SuggestionsTileView";
    private static boolean enabled;
    private static boolean awaitingScan;
    private final WeakHashMap<ViewGroup, Cells> layouts = new WeakHashMap<>();

    static void prepareState(boolean active) {
        enabled = active;
        if (!active) awaitingScan = false;
    }

    static void setAwaitingScan(boolean awaiting) {
        awaitingScan = awaiting;
    }

    static String[] withCapacity(String[] input) {
        return ChromeCommandLineFeatures.withCapacity(input);
    }

    public static void install(ClassLoader loader) {
        if (!enabled) return;
        if (awaitingScan && ChromeHostResolver.capacityDetected()) HookStatus.restartRequired(LIMIT);
        else installLimit();
        try {
            new NtpGrid().bind(loader);
        } catch (Exception | LinkageError failure) {
            HookStatus.failed(GRID, failure);
        }
    }

    private static void installLimit() {
        try {
            if (!ChromeCommandLineFeatures.ntpExpanded()) throw new IllegalStateException("Native capacity not configured");
            HookInstaller.additional(ChromeHostResolver.require("ntp_under_limit"), new HookInstaller.Callback(LIMIT) {
                @Override protected void afterCall(HookInstaller.Call call) {
                    if (!call.hasThrowable()) call.setResult(true);
                }
            });
        } catch (Exception | LinkageError failure) {
            HookStatus.failed(LIMIT, failure);
        }
    }

    private void bind(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> layout = Class.forName("org.chromium.chrome.browser.suggestions.tile.MostVisitedTilesLayout", false, loader);
        Class<?> tile = Class.forName(TILE, false, loader);
        Method resize = HostReflection.declaredMethod(View.class, "setMeasuredDimension", int.class, int.class);
        resize.setAccessible(true);
        var drag = new NtpGridDrag(ChromeHostResolver.require("ntp_reorder"),
                ChromeHostResolver.require("ntp_draggable"), ChromeHostResolver.requireField("ntp_view_suggestion"));
        HookInstaller.group(Map.of(
                HostReflection.declaredMethod(layout, "onMeasure", int.class, int.class), new HookInstaller.Callback(GRID) {
                    @Override protected void afterCall(HookInstaller.Call call) throws ReflectiveOperationException {
                        if (call.hasThrowable()) return;
                        ViewGroup group = (ViewGroup) call.thisObject;
                        drag.cancel(group);
                        layouts.remove(group);
                        if (!(group.getParent() instanceof HorizontalScrollView scroll)) return;
                        int width = View.MeasureSpec.getSize((int) call.args[0]);
                        if (width == 0) width = scroll.getWidth() - scroll.getPaddingLeft() - scroll.getPaddingRight();
                        int count = 0, maxWidth = 0, maxHeight = 0;
                        for (int i = 0; i < group.getChildCount(); i++) {
                            View child = group.getChildAt(i);
                            if (child.getVisibility() == View.GONE || !tile.isInstance(child)) continue;
                            count++;
                            maxWidth = Math.max(maxWidth, child.getMeasuredWidth());
                            maxHeight = Math.max(maxHeight, child.getMeasuredHeight());
                        }
                        int gap = Math.round(8 * group.getResources().getDisplayMetrics().density);
                        Cells cells = Cells.wrap(width, maxWidth, maxHeight, gap, count);
                        if (cells == null) return;
                        resize.invoke(group, width, cells.height());
                        layouts.put(group, cells);
                    }
                },
                HostReflection.declaredMethod(layout, "onLayout", boolean.class, int.class, int.class, int.class, int.class),
                new HookInstaller.Callback(GRID) {
                    @Override protected void afterCall(HookInstaller.Call call) {
                        if (call.hasThrowable()) return;
                        ViewGroup group = (ViewGroup) call.thisObject;
                        Cells cells = layouts.get(group);
                        if (cells == null) return;
                        boolean rtl = group.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                        int index = 0;
                        for (int i = 0; i < group.getChildCount(); i++) {
                            View child = group.getChildAt(i);
                            if (child.getVisibility() == View.GONE) continue;
                            if (!tile.isInstance(child)) {
                                child.layout(0, 0, 0, 0);
                                continue;
                            }
                            int left = cells.center(index, rtl) - child.getMeasuredWidth() / 2;
                            int top = cells.top(index++);
                            child.layout(left, top, left + child.getMeasuredWidth(), top + child.getMeasuredHeight());
                        }
                    }
                },
                ChromeHostResolver.require("ntp_touch"), new HookInstaller.Callback(GRID) {
                    @Override protected void beforeCall(HookInstaller.Call call) throws ReflectiveOperationException {
                        View view = (View) call.args[0];
                        if (view.getParent() instanceof ViewGroup group && layouts.containsKey(group)) {
                            drag.handle(call, group, view, (android.view.MotionEvent) call.args[1]);
                        }
                    }
                }));
    }

    record Cells(int width, int columns, int rows, int rowHeight, int gap) {
        static Cells wrap(int width, int itemWidth, int itemHeight, int gap, int count) {
            if (itemWidth <= 0 || itemHeight <= 0 || width < itemWidth) return null;
            int columns = width / itemWidth;
            if (count <= columns) return null;
            return new Cells(width, columns, (count + columns - 1) / columns, itemHeight, gap);
        }
        int height() { return rows * rowHeight + (rows - 1) * gap; }
        int top(int i) { return i / columns * (rowHeight + gap); }
        int center(int i, boolean rtl) {
            int x = (2 * (i % columns) + 1) * width / (2 * columns);
            return rtl ? width - x : x;
        }
    }
}
