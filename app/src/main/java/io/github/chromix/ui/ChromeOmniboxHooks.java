package io.github.chromix.ui;

import io.github.chromix.script.ChromeFlag;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Filter ordinary search-history rows after Chrome assigns their action indices. */
final class ChromeOmniboxHooks {
    private static final int SEARCH_HISTORY = 7;

    private static final class Build {
        final Object manager;
        Set<Object> hidden;
        boolean empty;

        Build(Object manager) {
            this.manager = manager;
        }
    }

    private static final List<String> IDS = List.of("omnibox_basic", "omnibox_publish", "omnibox_build", "omnibox_show");

    static void sync(NativeScriptUi ui) {
        if (!ui.store.chrome(ChromeFlag.HIDE_SEARCH_HISTORY)) {
            for (String id : IDS) HookInstaller.disable(id);
            return;
        }
        if (IDS.stream().allMatch(HookStatus::isInstalled)) return;
        try {
            install(ui);
        } catch (RuntimeException | LinkageError failure) {
            for (String id : IDS) {
                if (HookInstaller.disable(id)) HookStatus.failed(id, failure);
            }
            HookInstaller.error(failure);
        }
    }

    private static void install(NativeScriptUi ui) {
        Method build = ChromeHostResolver.require("omnibox_build");
        Method basic = ChromeHostResolver.require("omnibox_basic");
        Method publish = ChromeHostResolver.require("omnibox_publish");
        Field type = ChromeHostResolver.requireField("omnibox_type");
        Field model = ChromeHostResolver.requireField("omnibox_row_model");
        Field result = ChromeHostResolver.requireField("omnibox_result");
        Field matches = ChromeHostResolver.requireField("omnibox_matches");
        Field manager = ChromeHostResolver.requireField("omnibox_manager");
        Field source = ChromeHostResolver.requireField("omnibox_source");
        Field defaultAllowed = ChromeHostResolver.requireField("omnibox_default_allowed");
        Field lastText = ChromeHostResolver.requireField("omnibox_last_text");
        Method show = ChromeHostResolver.require("omnibox_show");
        Field values = ChromeHostResolver.requireField("menu_model_values");
        Object position = ChromeHostResolver.get("omnibox_position", null);
        Object divider = ChromeHostResolver.get("omnibox_divider", null);
        Object separator = ChromeHostResolver.get("omnibox_separator", null);
        Object header = ChromeHostResolver.get("omnibox_header", null);
        Object index = ChromeHostResolver.get("omnibox_group_index", null);
        Object size = ChromeHostResolver.get("omnibox_group_size", null);
        ThreadLocal<Build> current = new ThreadLocal<>();
        HookInstaller.optionalMethod(basic, new HookInstaller.Callback("omnibox_basic") {
            @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                Build scope = current.get();
                if (scope == null || type.getInt(call.args[1]) != SEARCH_HISTORY) return;
                // A horizontal card shares one model across several matches.
                Object total = ((Map<?, ?>) values.get(call.args[2])).get(size);
                if (!(total instanceof Integer count) || count < 1) return;
                if (scope.hidden == null) scope.hidden = Collections.newSetFromMap(new IdentityHashMap<>());
                scope.hidden.add(call.args[2]);
            }
        });
        HookInstaller.optionalMethod(publish, new HookInstaller.Callback("omnibox_publish") {
            @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                Build scope = current.get();
                if (scope == null || scope.hidden == null) return;
                List<?> original = (List<?>) source.get(scope.manager);
                if (original == null || !(call.args[0] instanceof List<?> displayed)) return;
                // The generic ListModel publisher is also used outside Omnibox.
                // Only touch an update containing the exact rows from this build.
                if (original.size() != displayed.size()) return;
                List<Object> visible = new ArrayList<>(displayed.size());
                for (int i = 0; i < displayed.size(); i++) {
                    Object row = displayed.get(i);
                    if (original.get(i) != row || !model.getDeclaringClass().isInstance(row)) return;
                    if (!scope.hidden.contains(model.get(row))) visible.add(row);
                }
                if (visible.size() == displayed.size()) return;
                for (int i = 0; i < displayed.size();) {
                    Map<Object,Object> first = properties(displayed.get(i), model, values);
                    if (!(first.get(size) instanceof Integer count) || count < 1 || count > displayed.size() - i
                            || !Integer.valueOf(0).equals(first.get(index))) { i++; continue; }
                    List<Map<Object,Object>> kept = new ArrayList<>();
                    for (int j = 0; j < count; j++) {
                        Object row = displayed.get(i + j);
                        if (!scope.hidden.contains(model.get(row))) kept.add(properties(row, model, values));
                    }
                    if (kept.size() < count)
                        restyleGroup(first, kept, position, divider, separator, header, index, size);
                    i += count;
                }
                source.set(scope.manager, visible);
                call.args[0] = visible;
                scope.empty = visible.isEmpty();
            }
        });
        HookInstaller.optionalMethod(build, new HookInstaller.Callback("omnibox_build") {
            @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                Build scope = current.get();
                if (!ui.store.chrome(ChromeFlag.HIDE_SEARCH_HISTORY)) {
                    if (scope != null) {
                        current.remove();
                        call.cleanup = () -> current.set(scope);
                    }
                    return;
                }
                if (scope != null) current.remove();
                call.cleanup = () -> {
                    if (scope == null) current.remove();
                    else current.set(scope);
                };
                Object batch = result.get(call.thisObject);
                if (batch == null || !(matches.get(batch) instanceof List<?> list) || list.isEmpty()) return;
                current.set(new Build(manager.get(call.thisObject)));
            }
            @Override protected void afterCall(HookInstaller.Call call) {
                Build scope = current.get();
                if (scope == null) return;
                if (scope.empty && !call.hasThrowable()) call.setResult(false);
            }
        });
        HookInstaller.optionalMethod(show, new HookInstaller.Callback("omnibox_show") {
            @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                if (!ui.store.chrome(ChromeFlag.HIDE_SEARCH_HISTORY)) return;
                if (call.args[1] == null || !(matches.get(call.args[1]) instanceof List<?> list) || list.isEmpty()) return;
                Object first = list.get(0);
                if (type.getInt(first) != SEARCH_HISTORY || !defaultAllowed.getBoolean(first)) return;
                // The mediator reads this flag before publishing the inline completion.
                call.cleanup = () -> defaultAllowed.setBoolean(first, true);
                defaultAllowed.setBoolean(first, false);
            }
            @Override protected void afterCall(HookInstaller.Call call) throws Exception {
                if (call.hasThrowable() || !ui.store.chrome(ChromeFlag.HIDE_SEARCH_HISTORY)) return;
                Object batch = result.get(call.thisObject);
                if (batch != null && matches.get(batch) instanceof List<?> list && !list.isEmpty()
                        && type.getInt(list.get(0)) == SEARCH_HISTORY) {
                    // Enter ordinarily reuses match zero when this string equals the edit
                    // text. Null selects Chrome's own classify-and-navigate fallback.
                    lastText.set(call.thisObject, null);
                }
            }
        });
    }

    static void restyleGroup(Map<Object,Object> first, List<Map<Object,Object>> kept,
            Object position, Object divider, Object separator, Object header, Object index, Object size) {
        for (int j = 0; j < kept.size(); j++) {
            Map<Object,Object> props = kept.get(j);
            boolean last = j == kept.size() - 1;
            props.put(position, (j == 0 ? 1 : 0) | (last ? 2 : 0));
            props.put(divider, !last);
            if (j == 0 && props != first) {
                props.put(separator, first.get(separator));
                if (first.containsKey(header)) props.put(header, first.get(header));
            }
            props.put(index, j);
            props.put(size, kept.size());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Object,Object> properties(Object row, Field model, Field values) throws IllegalAccessException {
        return (Map<Object,Object>) values.get(model.get(row));
    }
}
