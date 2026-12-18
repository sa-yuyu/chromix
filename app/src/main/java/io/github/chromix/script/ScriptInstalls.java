package io.github.chromix.script;

import java.util.HashMap;
import java.util.Map;
import io.github.chromix.script.ScriptUpdateController.InstallState;

/** Owned by the UI thread. Only the task that started an install can publish its result. */
final class ScriptInstalls {
    private final Map<String, InstallState> states = new HashMap<>();

    InstallState start(ScriptStore.Entry entry, boolean reinstall) {
        if (busy(entry)) return null;
        var task = new InstallState(entry, true, reinstall ? "正在重新下载并覆盖安装…" : "正在下载并安装更新…");
        states.put(entry.id, task);
        return task;
    }

    InstallState forEntry(ScriptStore.Entry entry) {
        InstallState state = states.get(entry.id);
        return state != null && state.entry.sameContent(entry) ? state : null;
    }

    boolean busy(ScriptStore.Entry entry) {
        InstallState state = forEntry(entry);
        return state != null && state.busy;
    }

    boolean finish(InstallState task, ScriptStore.Entry result, ScriptStore.Entry current, String message) {
        if (!states.remove(task.entry.id, task)) return false;
        if (result == null || !result.sameContent(current)) return false;
        states.put(result.id, new InstallState(result, false, message));
        return true;
    }

    void forget(String id) { states.remove(id); }
    void clearFinished() { states.values().removeIf(state -> !state.busy); }
}
