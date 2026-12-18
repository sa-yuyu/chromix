package io.github.chromix.script;

import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/** One consistent view of the installed scripts, including in-progress update offers. */
public record ScriptCatalog(List<Row> rows, int enabled, int available) {
    public record Row(ScriptStore.Entry entry, ScriptUpdateController.UpdateState update,
                      ScriptUpdateController.InstallState install) {
        public boolean available() {
            return update != null && update.check != null && update.check.available();
        }

        public boolean ready() { return available() && (install == null || !install.busy); }

        private boolean matches(String query, Locale locale) {
            if (query.isEmpty()) return true;
            UserScript script = entry.script;
            return script.displayName(locale).toLowerCase(Locale.ROOT).contains(query)
                    || script.name.toLowerCase(Locale.ROOT).contains(query)
                    || String.join(" ", script.values("author")).toLowerCase(Locale.ROOT).contains(query);
        }
    }

    static ScriptCatalog snapshot(List<ScriptStore.Entry> entries,
            Function<ScriptStore.Entry, ScriptUpdateController.UpdateState> updates,
            Function<ScriptStore.Entry, ScriptUpdateController.InstallState> installs) {
        List<Row> rows = new ArrayList<>(entries.size());
        int enabled = 0, available = 0;
        for (var entry : entries) {
            var row = new Row(entry, updates.apply(entry), installs.apply(entry));
            if (entry.enabled) enabled++;
            if (row.available()) available++;
            rows.add(row);
        }
        return new ScriptCatalog(List.copyOf(rows), enabled, available);
    }

    public List<Row> visible(int filter, String search, int order, Locale locale) {
        String query = search.toLowerCase(Locale.ROOT);
        List<Row> result = new ArrayList<>();
        for (Row row : rows) {
            if (filter == 1 && !row.entry.enabled || filter == 2 && !row.available()) continue;
            if (row.matches(query, locale)) result.add(row);
        }
        if (order == 1) {
            Collator collator = Collator.getInstance(locale);
            result.sort((a, b) -> collator.compare(a.entry.script.displayName(locale), b.entry.script.displayName(locale)));
        } else if (order == 2) {
            result.sort((a, b) -> Long.compare(b.entry.updatedAt, a.entry.updatedAt));
        }
        return result;
    }
}
