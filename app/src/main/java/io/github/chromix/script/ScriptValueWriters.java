// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Main-thread writers for one connection. Instances in different frames can share a script ID. */
final class ScriptValueWriters {
    private final Map<ScriptEngine.Instance, String> pending = new LinkedHashMap<>();

    boolean isEmpty() { return pending.isEmpty(); }

    // Only the first pending writer posts a publication pass. Each reply still has its own timeout.
    boolean await(ScriptEngine.Instance writer, String scriptId, JSONObject reply, long revision) {
        writer.values.awaitPublication(reply, revision);
        return pending.putIfAbsent(writer, scriptId) == null && pending.size() == 1;
    }

    boolean expire(ScriptEngine.Instance writer, JSONObject reply) {
        if (!writer.values.expire(reply)) return false;
        if (!writer.values.awaitingPublication()) pending.remove(writer);
        return true;
    }

    void cancel(ScriptEngine.Instance writer, Consumer<JSONObject> cancelTimeout) {
        if (pending.remove(writer) != null) writer.values.cancelPublication(cancelTimeout);
    }

    void cancelAll(Consumer<JSONObject> cancelTimeout) {
        for (var writer : new ArrayList<>(pending.keySet())) cancel(writer, cancelTimeout);
    }

    // Failed scripts keep their confirmations until retry, cancellation or timeout.
    // Return whether a healthy writer still needs a newer registration.
    boolean publish(ScriptPreparationState state, long installed, Consumer<JSONObject> cancelTimeout,
                    BiConsumer<ScriptEngine.Instance, JSONObject> deliver) {
        boolean needsPublication = false;
        var it = pending.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            if (state.ids().contains(entry.getValue())) continue;
            var writer = entry.getKey();
            writer.values.publish(installed, reply -> {
                cancelTimeout.accept(reply);
                deliver.accept(writer, reply);
            });
            if (writer.values.awaitingPublication()) needsPublication = true;
            else it.remove();
        }
        return needsPublication;
    }
}
