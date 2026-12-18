// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.script.ScriptStore.Entry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Script rows, parsed sources and the read-only lookup index. Writers hold the store lock. */
final class ScriptEntries {
    private final ScriptStore store;

    ScriptEntries(ScriptStore store) { this.store = store; }

    private volatile List<Entry> cachedEntries;
    private volatile java.util.Map<String, Entry> cachedById;
    private void invalidateEntries() { cachedEntries = null; cachedById = null; }

    private final android.util.LruCache<String, UserScript> parsed = new android.util.LruCache<>(32 * 1024 * 1024) {
        @Override protected int sizeOf(String key, UserScript script) { return script.source.length() * 2; }
    };
    List<Entry> all() {
        List<Entry> cached = cachedEntries;
        if (cached != null) return new ArrayList<>(cached);
        List<Entry> result = readAll(store.getReadableDatabase(), parsed);
        java.util.Map<String, Entry> byId = new java.util.HashMap<>();
        for (Entry item : result) byId.put(item.id, item);
        cachedById = java.util.Collections.unmodifiableMap(byId);
        cachedEntries = java.util.Collections.unmodifiableList(new ArrayList<>(result));
        return result;
    }

    static List<Entry> readInTx(SQLiteDatabase db) {
        return readAll(db, null);
    }

    private static List<Entry> readAll(SQLiteDatabase db, android.util.LruCache<String, UserScript> cache) {
        List<Entry> result = new ArrayList<>();
        try (Cursor c = db.query("scripts", new String[]{"id", "enabled", "source_url", "updated_at"},
                null, null, null, null, "rowid")) {
            while (c.moveToNext()) result.add(entry(db, c, cache));
        }
        return result;
    }

    Entry find(String id) {
        if (id == null) return null;
        java.util.Map<String, Entry> byId = cachedById;
        if (byId != null) return byId.get(id);
        synchronized (store) {
            byId = cachedById;
            if (byId != null) return byId.get(id);
            all();
            return cachedById.get(id);
        }
    }

    private static Entry entry(SQLiteDatabase db, Cursor c, android.util.LruCache<String, UserScript> cache) {
        String id = c.getString(0);
        UserScript script = cache == null ? null : cache.get(id);
        if (script == null) {
            script = UserScript.parse(ScriptStore.readLargeText(db, "scripts", "source", "id", id, UserScript.MAX_BYTES));
            if (cache != null) cache.put(id, script);
        }
        return new Entry(id, script, c.getInt(1) != 0, c.getString(2), c.getLong(3));
    }

    Entry duplicate(UserScript script, String exceptId) {
        for (Entry e : all()) {
            if (!e.id.equals(exceptId) && e.script.name.equals(script.name)
                    && e.script.namespace.equals(script.namespace)) return e;
        }
        return null;
    }

    private record SavedScript(String id, UserScript script) {}

    private SavedScript writeScriptInTx(SQLiteDatabase db, String id, UserScript parsedScript, boolean enabled, String sourceUrl,
            boolean reinstall) {
        Entry previous = id == null ? null : find(id);
        if (duplicate(parsedScript, id) != null) throw new IllegalArgumentException("已存在同名、同命名空间脚本，请编辑原脚本");
        if (id == null) {
            if (all().size() >= ScriptStore.MAX_SCRIPTS) throw new IllegalArgumentException("最多保存 100 个脚本");
            id = UUID.randomUUID().toString();
        } else if (previous == null) throw new IllegalArgumentException("脚本已被删除");
        ContentValues row = new ContentValues();
        row.put("id", id); row.put("source", parsedScript.source); row.put("enabled", enabled ? 1 : 0);
        row.put("source_url", sourceUrl.isEmpty() ? "" : ScriptRemote.url(sourceUrl));
        boolean refreshAssets = reinstall && previous != null
                && (!parsedScript.values("require").isEmpty() || !parsedScript.values("resource").isEmpty());
        long updatedAt = System.currentTimeMillis();
        if (previous != null && previous.script.source.equals(parsedScript.source)) {
            // In-flight loads and precompiled scripts must not survive a same-source dependency refresh.
            if (!refreshAssets) updatedAt = previous.updatedAt;
            else if (updatedAt == previous.updatedAt) updatedAt++;
        }
        row.put("updated_at", updatedAt);
        if (reinstall && previous != null) db.delete("script_assets", "script_id = ?", new String[]{id});
        persistScript(db, row, previous);
        return new SavedScript(id, parsedScript);
    }

    static void persistScript(SQLiteDatabase db, ContentValues row, Entry previous) {
        // all() uses rowid for the default order. REPLACE deletes the row and appends a new one.
        if (previous == null) {
            db.insertOrThrow("scripts", null, row);
        } else if (db.update("scripts", row, "id = ?", new String[]{previous.id}) != 1) {
            throw new IllegalStateException("脚本保存失败");
        }
    }

    String save(String id, String source, boolean enabled, String sourceUrl) {
        SavedScript saved = writeScriptInTx(store.getWritableDatabase(), id, UserScript.parse(source), enabled, sourceUrl, false);
        return publish(saved);
    }

    private String publish(SavedScript saved) {
        parsed.put(saved.id, saved.script);
        invalidateEntries();
        return saved.id;
    }

    /** Reject stale previews and preserve the latest enable flag on updates. */
    String installOnline(Entry expected, String source, String origin, String assets) {
        SQLiteDatabase db = store.getWritableDatabase(); db.beginTransaction();
        SavedScript saved = null;
        try {
            Entry current = expected == null ? null : find(expected.id);
            if (expected != null && !expected.sameContent(current)) {
                throw new IllegalStateException("脚本已修改或删除，请重新检查更新");
            }
            UserScript parsedScript = UserScript.parse(source);
            if (expected != null && (!expected.script.name.equals(parsedScript.name)
                    || !expected.script.namespace.equals(parsedScript.namespace))) {
                throw new IllegalArgumentException("脚本身份与预览不一致");
            }
            saved = writeScriptInTx(db, current == null ? null : current.id, parsedScript,
                    current == null || current.enabled, origin, true);
            if (assets != null) ScriptAssetCache.insert(db, saved.id, saved.script.source, assets);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return publish(saved);
    }

    void invalidate(String id) {
        if (id == null) parsed.evictAll();
        else parsed.remove(id);
        invalidateEntries();
    }

    void enable(String id, boolean enabled) {
        ContentValues row = new ContentValues(); row.put("enabled", enabled ? 1 : 0);
        store.getWritableDatabase().update("scripts", row, "id = ?", new String[]{id});
        invalidateEntries();
    }
}
