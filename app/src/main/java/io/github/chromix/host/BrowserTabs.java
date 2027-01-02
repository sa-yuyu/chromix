// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import static io.github.chromix.host.ChromeHostResolver.call;
import static io.github.chromix.host.HostReflection.callMethod;

import android.app.Activity;
import android.graphics.Bitmap;
import android.net.Uri;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** A window-local snapshot. Host objects are valid only on the UI thread while the sheet is open. */
public final class BrowserTabs {
    public record Tab(Object handle, Object group, boolean selected) {}
    public record Group(Object id, String title, int color, int size) {}
    public record Page(String title, String domain, Bitmap icon, boolean newTab) {
        public Page(String title, String domain, Bitmap icon) {
            this(title, domain, icon, "newtab".equals(domain));
        }
        public boolean isNewTab() { return newTab; }
    }

    private final Activity activity;
    private final Object model;
    private final boolean incognito;
    private boolean closedLastTab;
    private final List<Tab> tabs = new ArrayList<>();
    private final Map<Object, Group> groups = new LinkedHashMap<>();

    public static boolean unlocked(Activity activity) {
        try {
            Object profile = callMethod(ChromeHost.model(activity), "getProfile");
            if (profile == null) return false;
            Object enabled = call("tabs_lock_enabled", null, profile);
            if (Boolean.FALSE.equals(enabled)) return true;
            if (!Boolean.TRUE.equals(enabled)) return false;
            Object selector = call("tab_selector", activity);
            Object controller = ChromeHostResolver.get("tabs_reauth", selector);
            return controller != null && Boolean.FALSE.equals(ChromeHostResolver.get("tabs_pending", controller));
        } catch (Exception | LinkageError unavailable) {
            return false;
        }
    }

    public BrowserTabs(Activity activity, boolean incognito) throws Exception {
        this.activity = activity;
        this.incognito = incognito;
        if (incognito && !unlocked(activity)) throw new IllegalStateException();
        model = ChromeHost.model(activity, incognito);
        require(model != null);
        require(ChromeHost.incognito(model) == incognito);
        int count = count();
        if (count == 0) return;
        Object current = ChromeHost.activeTab(activity);
        Map<Object, Integer> sizes = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            Object tab = at(i);
            if (tab == null) continue;
            Object id = callMethod(tab, "getTabGroupId");
            tabs.add(new Tab(tab, id, tab == current));
            if (id != null) sizes.merge(id, 1, Integer::sum);
        }
        for (var entry : sizes.entrySet()) {
            Object id = entry.getKey();
            groups.put(id, new Group(id, (String) callMethod(model, "getTabGroupTitle", id),
                    (Integer) callMethod(model, "getTabGroupColor", id), entry.getValue()));
        }
    }

    // The groups page is backed by the regular profile only. Keep all private tabs
    // reachable from their own protected page, including private tab groups.
    static boolean visible(boolean incognito, Object inside, Object group) {
        return incognito || Objects.equals(inside, group);
    }

    public List<Tab> tabs(Object inside) {
        List<Tab> result = new ArrayList<>();
        for (Tab tab : tabs) {
            if (visible(incognito, inside, tab.group)) result.add(tab);
        }
        return result;
    }
    public Group group(Object id) { return groups.get(id); }
    public List<Group> groups() { return new ArrayList<>(groups.values()); }

    private int count() { return (Integer) callMethod(model, "getCount"); }
    private Object at(int index) { return callMethod(model, "getTabAt", index); }
    private static void require(boolean ok) { if (!ok) throw new IllegalStateException(); }

    private void check() throws Exception {
        require(!incognito || unlocked(activity));
        require(ChromeHost.model(activity, incognito) == model);
    }

    private void checkGroup(Object id) throws Exception {
        check();
        require(!incognito && groups.containsKey(id) && Boolean.TRUE.equals(callMethod(model, "containsTabGroup", id)));
    }

    private int index(Tab target) throws Exception {
        check();
        for (int i = 0, n = count(); i < n; i++) {
            if (at(i) == target.handle && !ScriptBrowser.closed(target.handle)) {
                require(Objects.equals(target.group, callMethod(target.handle, "getTabGroupId")));
                return i;
            }
        }
        throw new IllegalStateException();
    }

    // Resolve titles and favicons only for visible rows. Never request a URL over the network.
    public Page page(Tab row) throws Exception {
        Object tab = row.handle;
        require(!ScriptBrowser.closed(tab) && ChromeHost.incognito(tab) == incognito);
        return describe(tab);
    }

    public static Page describe(Object tab) throws Exception {
        String title = (String) callMethod(tab, "getTitle");
        String spec = ChromeHost.urlSpec(callMethod(tab, "getUrl"));
        Uri url = spec == null ? Uri.EMPTY : Uri.parse(spec);
        String domain = url.getHost();
        if ("newtab".equals(domain)
                && ("chrome".equals(url.getScheme()) || "chrome-native".equals(url.getScheme()))) {
            return new Page(title, domain, null, true);
        }
        Bitmap icon = null;
        try {
            Class<?> favicon = ChromeHost.type(tab, "org.chromium.chrome.browser.tab.TabFavicon");
            icon = (Bitmap) HostReflection.callStaticMethod(favicon, "getBitmapWithFallback", tab, false);
        } catch (Exception | LinkageError ignored) { }
        return new Page(title, domain, icon, false);
    }

    public void select(Tab target) throws Exception {
        int position = index(target);
        // TabModelJniBridge.setIndex uses TabSelectionType.FROM_USER (3).
        call("tabs_select", model, position, 3);
    }

    private static final Object ALL_GROUPS = new Object();

    static List<Object> confirmedGroups(List<Tab> snapshot, int count, java.util.function.IntFunction<Object> at,
            java.util.function.Function<Object, Object> groupOf) {
        return confirmedTabs(snapshot, count, at, groupOf, false, ALL_GROUPS);
    }

    static List<Object> confirmedTabs(List<Tab> snapshot, int count, java.util.function.IntFunction<Object> at,
            java.util.function.Function<Object, Object> groupOf, boolean incognito) {
        return confirmedTabs(snapshot, count, at, groupOf, incognito, null);
    }

    static List<Object> confirmedTabs(List<Tab> snapshot, int count, java.util.function.IntFunction<Object> at,
            java.util.function.Function<Object, Object> groupOf, boolean incognito, Object group) {
        require(!incognito || group == null);
        require(count > 0 && count == snapshot.size());
        List<Object> targets = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Object tab = at.apply(i);
            Tab saved = snapshot.get(i);
            require(tab != null && tab == saved.handle && Objects.equals(groupOf.apply(tab), saved.group));
            if (group == ALL_GROUPS ? saved.group != null : visible(incognito, group, saved.group)) targets.add(tab);
        }
        require(!targets.isEmpty());
        return targets;
    }

    // Opening a tab can trigger model observers. Only accept the original snapshot plus the new tab.
    static void checkReplacement(List<Tab> snapshot, Object added, int count, java.util.function.IntFunction<Object> at,
            java.util.function.Function<Object, Object> groupOf) {
        require(added != null && count == snapshot.size() + 1 && groupOf.apply(added) == null);
        int original = 0;
        for (int i = 0; i < count; i++) {
            Object tab = at.apply(i);
            if (tab == added) continue;
            require(original < snapshot.size());
            Tab saved = snapshot.get(original++);
            require(tab == saved.handle && Objects.equals(groupOf.apply(tab), saved.group));
        }
        require(original == snapshot.size());
    }

    public boolean closedLastTab() { return closedLastTab; }

    private int ensureReplacement(int before) throws Exception {
        // Chrome may finish the window as soon as the last tab starts closing.
        Object added = ChromeHost.open(activity, "chrome://newtab/", null, before, true, false);
        check();
        int after = count();
        checkReplacement(tabs, added, after, this::at, t -> callMethod(t, "getTabGroupId"));
        require(!ScriptBrowser.closed(added) && !ChromeHost.incognito(added));
        closedLastTab = true;
        return after;
    }

    public boolean close(Tab single) throws Exception {
        closedLastTab = false;
        check();
        Object builder;
        int before = count();
        if (single != null) {
            index(single);
            builder = call("tabs_single", null, single.handle);
            if (!incognito && before == 1) before = ensureReplacement(before);
        } else {
            // A newly opened tab was not part of the confirmation. Reject stale batches.
            List<Object> targets = confirmedTabs(tabs, before, this::at, t -> callMethod(t, "getTabGroupId"), incognito);
            for (Object tab : targets) require(!ScriptBrowser.closed(tab) && ChromeHost.incognito(tab) == incognito);
            builder = call("tabs_multiple", null, targets);
            if (!incognito) before = ensureReplacement(before);
        }
        return remove(builder, before);
    }

    public boolean canCloseAllGroups() {
        return !incognito && !groups.isEmpty() && ChromeHostResolver.has("tabs_hide_groups");
    }

    public boolean closeAllGroups() throws Exception {
        closedLastTab = false;
        check();
        require(canCloseAllGroups());
        int before = count();
        List<Object> targets = confirmedGroups(tabs, before, this::at, t -> callMethod(t, "getTabGroupId"));
        for (Object tab : targets) require(!ScriptBrowser.closed(tab) && !ChromeHost.incognito(tab));
        Object builder = call("tabs_multiple", null, targets);
        if (targets.size() == before) before = ensureReplacement(before);
        // A single undoable batch. Chrome's default for multiple tabs deletes saved groups.
        ChromeHostResolver.set("tabs_hide_groups", builder, true);
        return remove(builder, before);
    }

    private boolean remove(Object builder, int before) {
        Object remover = call("tabs_remover", model);
        call("tabs_close", remover, call("tabs_build", builder), true, null);
        int remaining = count();
        // Regular windows get a replacement tab. A private model can actually become empty.
        if (incognito && remaining == 0) closedLastTab = true;
        // If Chrome needs a further confirmation, uncover its dialog.
        return remaining < before;
    }

    public boolean canCloseGroup() {
        return !incognito && ChromeHostResolver.has("tabs_close_group");
    }

    public boolean canCreateGroup() {
        return !incognito && ChromeHostResolver.has("tabs_group");
    }

    public boolean canAddToGroup() {
        return !incognito && ChromeHostResolver.has("tabs_merge");
    }

    public boolean canUngroup() {
        return !incognito && ChromeHostResolver.has("tabs_ungrouper") && ChromeHostResolver.has("tabs_ungroup");
    }

    public boolean closeGroup(Object id) throws Exception {
        closedLastTab = false;
        checkGroup(id);
        require(canCloseGroup());
        int before = count();
        List<Object> targets = confirmedTabs(tabs, before, this::at, t -> callMethod(t, "getTabGroupId"), false, id);
        for (Object tab : targets) require(!ScriptBrowser.closed(tab) && !ChromeHost.incognito(tab));
        if (targets.size() == before) before = ensureReplacement(before);
        // TabClosingSource.UNKNOWN, allowUndo, hideTabGroups (false would delete the saved group).
        call("tabs_close_group", null, model, id, 0, true, true, null);
        return count() < before;
    }

    public void recentTabs() throws Exception {
        check();
        require(!incognito);
        // The native menu uses the active profile, which may differ from the selected sheet page.
        require(ChromeHost.open(activity, "chrome-native://recent-tabs/", null, count(), true, false) != null);
    }

    public boolean ungroup(Object id) throws Exception {
        checkGroup(id);
        call("tabs_ungroup", call("tabs_ungrouper", model), id);
        return Boolean.FALSE.equals(callMethod(model, "containsTabGroup", id));
    }

    public void update(Object id, String title, int color) throws Exception {
        checkGroup(id);
        writeVisuals(id, title, color);
    }

    private void writeVisuals(Object id, String title, int color) {
        callMethod(model, "setTabGroupVisualData", id, title, color,
                callMethod(model, "getTabGroupCollapsed", id));
    }

    private static void closeOrphan(Object tab) {
        try {
            if (tab != null && !ScriptBrowser.closed(tab)) ChromeHost.closeTab(tab);
        } catch (Exception | LinkageError ignored) {}
    }

    public Object createGroup(String title, int color) throws Exception {
        check();
        require(canCreateGroup());
        Object tab = ChromeHost.open(activity, "chrome://newtab/", null, count(), false);
        try {
            require(tab != null && callMethod(tab, "getTabGroupId") == null);
            call("tabs_group", model, tab);
            Object id = callMethod(tab, "getTabGroupId");
            require(id != null && Boolean.TRUE.equals(callMethod(model, "containsTabGroup", id)));
            writeVisuals(id, title, color);
            return id;
        } catch (Exception | LinkageError failure) {
            closeOrphan(tab);
            throw failure;
        }
    }

    public void addToGroup(Object id) throws Exception {
        checkGroup(id);
        require(canAddToGroup());
        Object tab = ChromeHost.open(activity, "chrome://newtab/", null, count(), true);
        try {
            require(tab != null);
            if (callMethod(tab, "getTabGroupId") == null) {
                call("tabs_merge", model, List.of(tab), id, null, 1);
            }
            require(Objects.equals(id, callMethod(tab, "getTabGroupId")));
        } catch (Exception | LinkageError failure) {
            closeOrphan(tab);
            throw failure;
        }
    }

    // These IDs belong to Chrome's resource table, not the module.
    @android.annotation.SuppressLint("DiscouragedApi")
    public void add() throws Exception {
        check();
        String name = incognito ? "new_incognito_tab_menu_id" : "new_tab_menu_id";
        int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
        require(id != 0);
        call("menu_click", activity, id, true, null, null);
    }
}
