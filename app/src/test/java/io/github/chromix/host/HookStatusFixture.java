package io.github.chromix.host;

public final class HookStatusFixture {
    private HookStatusFixture() {}

    public static void resetHooks() {
        for (HookStatus.Entry entry : HookStatus.all()) {
            HookStatus.attempting(entry.id, "");
            HookStatus.removed(entry.id);
        }
    }

    private static void makeOkHook(String id) {
        HookStatus.attempting(id, "Host#ok()");
        HookStatus.Target point = HookStatus.target(id, "Host#ok()");
        HookStatus.registered(point, () -> {});
        HookStatus.installed(id);
        HookStatus.check();
        HookStatus.completed(point, null);
    }

    public static void attempting(String id, String target) {
        HookStatus.attempting(id, target);
    }

    public static void populate() {
        makeOkHook("document_dom");
        HookStatus.attempting("menu_click", "Host#pending()");
        HookStatus.Target pendingPoint = HookStatus.target("menu_click", "Host#pending()");
        HookStatus.registered(pendingPoint, () -> {});
        HookStatus.installed("menu_click");
        HookStatus.check();
        HookStatus.failed("settings_main", new IllegalStateException("line1\nline2"));
    }
}
