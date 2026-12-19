package io.github.chromix.script;

import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ScriptValuesDeviceTest extends AndroidTestCase {
    private static final String DB = "script-values-test.db";
    private ScriptStore store;
    private static final String SOURCE = "// ==UserScript==\n// @name storage\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
    @Override public void setUp() throws Exception {
        super.setUp(); getContext().deleteDatabase(DB); store = new ScriptStore(getContext(), DB);
    }
    @Override public void tearDown() throws Exception {
        store.close(); getContext().deleteDatabase(DB); super.tearDown();
    }
    private JSONObject data() throws Exception {
        return new JSONObject().put("object", "{\"value\":{\"name\":\"中文\",\"list\":[1,true,null]}}")
                .put("__proto__", "{\"value\":7}").put("nullable", "{\"value\":null}")
                .put("finite", "n123").put("string", "s中文").put("bool", "btrue")
                .put("tagged", "o{\"list\":[1,true,null]}")
                .put("nan", "nNaN").put("positive", "nInfinity").put("negative", "n-Infinity");
    }
    public void testValuesIsolatedPersistentAndPreservedAcrossSourceUpdates() throws Exception {
        String id = store.save(null, SOURCE, true), other = store.save(null, SOURCE.replace("@name storage", "@name other"), true);
        store.changeValues(id, data(), new JSONArray());
        store.save(id, SOURCE + "\n// changed", false);
        store.close(); store = new ScriptStore(getContext(), DB);
        assertEquals(data().toString(), store.values(id).toString()); assertEquals(0, store.values(other).length());
        store.changeValues(id, new JSONObject().put("object", "{}"), new JSONArray());
        long revision = store.valuesRevision();
        store.changeValues(id, new JSONObject().put("object", "{}"), new JSONArray());
        assertEquals(revision, store.valuesRevision());
        store.close(); store = new ScriptStore(getContext(), DB);
        assertFalse(store.values(id).has("object"));
        assertEquals("{\"value\":null}", store.values(id).getString("nullable"));
        store.delete(id); assertEquals(0, store.values(id).length());
        try { store.changeValues(id, data(), new JSONArray()); fail("Recreated deleted data"); }
        catch (IllegalStateException expected) { }
    }
    public void testBackupRoundTripOldBackupAndMalformedValues() throws Exception {
        String id = store.save(null, SOURCE, true); store.changeValues(id, data(), new JSONArray());
        String backup = store.backup(); store.delete(id); store.restore(backup);
        String restored = store.backup();
        assertEquals(new JSONObject(backup).getJSONObject("userscripts").toString(),
                new JSONObject(restored).getJSONObject("userscripts").toString());
        for (Object value : new Object[]{"not an object", JSONObject.NULL, new JSONObject().put("key", "not-json"),
                new JSONObject().put("key", "{\"other\":1}"), new JSONObject().put("key", "{\"value\":1}garbage"),
                new JSONObject().put("key", 3), new JSONObject().put("key", "n123x"),
                new JSONObject().put("key", "nNaN extra"), new JSONObject().put("key", "n+Infinity")}) {
            JSONObject invalid = new JSONObject(restored);
            invalid.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0).put("values", value);
            try { store.restore(invalid.toString()); fail("Accepted invalid values"); }
            catch (IllegalArgumentException expected) { }
            assertEquals(restored, store.backup());
        }
        JSONObject legacy = new JSONObject(backup);
        legacy.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0).remove("values");
        store.restore(legacy.toString()); assertEquals(0, store.values(id).length());
    }
    public void testLargeValuesKeysBackupAndTransactionFailure() throws Exception {
        String id = store.save(null, SOURCE, true); store.changeValues(id, data(), new JSONArray());
        String value = "容量😀".repeat(300000), longKey = "键😀".repeat(4096);
        JSONObject set = new JSONObject().put(longKey, new JSONObject().put("value", value).toString());
        for (int i = 0; i < 300; i++) set.put("key" + i, "{\"value\":" + i + "}");
        store.changeValues(id, set, new JSONArray());
        store.close(); store = new ScriptStore(getContext(), DB);
        assertEquals(value, new JSONObject(store.values(id).getString(longKey)).getString("value"));
        assertTrue(store.values(id).length() > 300);
        String before = store.backup();
        store.restore(before);
        String restored = store.backup();
        assertEquals(new JSONObject(before).getJSONObject("userscripts").toString(),
                new JSONObject(restored).getJSONObject("userscripts").toString());
        store.getWritableDatabase().execSQL("CREATE TRIGGER fail_values BEFORE INSERT ON script_values BEGIN SELECT RAISE(ABORT, 'test failure'); END");
        try { store.restore(before); fail("Restore ignored failed value write"); }
        catch (android.database.sqlite.SQLiteException | IllegalStateException expected) { }
        finally { store.getWritableDatabase().execSQL("DROP TRIGGER fail_values"); }
        assertEquals(restored, store.backup());
    }

    public void testRegisteredValuesReplayCommittedEditsInOrderAcrossCompaction() throws Exception {
        String id = store.save(null, SOURCE.replace("// @match", "// @grant GM_getValue\n// @match"), true);
        var entry = store.find(id);
        store.changeValues(id, new JSONObject().put("a", "n1").put("b", "n2").put("keep", "btrue"), null);
        var original = store.registrationValues(entry);
        assertNull(original.changes());
        store.changeValues(id, null, new JSONArray().put("a"));
        var removed = store.registrationValues(entry);
        store.changeValues(id, new JSONObject().put("a", "n3"), null);
        var latest = store.registrationValues(entry);
        assertSame(original.base(), latest.base());
        assertEquals(1, new JSONArray(removed.changes()).length());
        var patches = new JSONArray(latest.changes());
        assertEquals(2, patches.length());
        assertSame(JSONObject.NULL, patches.getJSONObject(0).get("a"));
        assertEquals("n3", patches.getJSONObject(1).getString("a"));
        assertEquals(store.valuesRevision(), latest.revision());
        store.changeValues(id, new JSONObject().put("a", "n3"), null);
        assertEquals(latest, store.registrationValues(entry));
        for (int i = 2; i < 64; i++) store.changeValues(id, new JSONObject().put("b", "n" + (i + 1)), null);
        assertEquals(64, new JSONArray(store.registrationValues(entry).changes()).length());
        store.changeValues(id, new JSONObject().put("b", "n65"), null);
        var merged = store.registrationValues(entry);
        assertNull(merged.changes());
        assertEquals(store.valuesText(id), merged.base());
        assertEquals("[\"b\",\"keep\",\"a\"]", new JSONObject(merged.base()).names().toString());
        store.changeValues(id, new JSONObject().put("a", "s" + "x".repeat(256 * 1024)), null);
        assertNull(store.registrationValues(entry).changes());
        store.changeValues(id, new JSONObject().put("a", "safter"), null);
        assertNotNull(store.registrationValues(entry).changes());
        String expected = store.valuesText(id);
        store.close();
        store = new ScriptStore(getContext(), DB);
        var reopened = store.registrationValues(store.find(id));
        assertEquals(expected, reopened.base());
        assertNull(reopened.changes());
    }

    public void testInjectedSnapshotSkipsOnlyTheMatchingFirstDelivery() throws Exception {
        String id = store.save(null, SOURCE.replace("// @match", "// @grant GM.getValue\n// @match"), true);
        var entry = store.find(id);
        var ids = java.util.Set.of(id);
        store.changeValues(id, new JSONObject().put("keep", "n1").put("gone", "n2"), null);
        var injected = store.valueSnapshot(entry);
        assertEquals(store.values(id).toString(), injected.text());
        var sync = new ScriptValueSync(entry, injected.revision());
        var first = sync.pending(store, ids, key -> true);
        assertEquals(0, first.changes().length());
        assertFalse(sync.known(id));

        // A peer deletes a key while the bridge is waiting for the first reply.
        store.changeValues(id, new JSONObject().put("added", "n3"), new JSONArray().put("gone"));
        sync.acknowledge(first.revision(), first.pending());
        assertTrue(sync.known(id));
        var delta = sync.pending(store, ids, key -> true).changes().getJSONObject(id);
        assertFalse(delta.has("keep"));
        assertSame(JSONObject.NULL, delta.get("gone"));
        assertEquals("n3", delta.getString("added"));

        var late = new ScriptValueSync(entry, injected.revision());
        var current = store.valueSnapshot(entry);
        var lost = new ScriptValueSync(entry, current.revision());
        lost.reset();
        for (var retry : java.util.List.of(late, lost, new ScriptValueSync(entry, -1))) {
            assertFalse(retry.known(id));
            assertEquals(current.text(), retry.pending(store, ids, key -> true).changes().getJSONObject(id).toString());
        }
    }

    public void testNonStorageBridgeOmitsOldValuesAfterGrantChange() throws Exception {
        String id = store.save(null, SOURCE.replace("// @match", "// @grant GM_setValue\n// @match"), true);
        store.changeValues(id, new JSONObject().put("old", "n1"), null);
        store.save(id, SOURCE.replace("// @match", "// @grant GM_log\n// @match"), true);
        var entry = store.find(id);
        assertNull(store.valueSnapshot(entry).text());
        assertNull(store.registrationValues(entry).base());
        assertNull(store.registrationValues(entry).changes());
        var sync = new ScriptValueSync(entry, -1);
        var next = sync.pending(store, java.util.Set.of(id), key -> true);
        assertEquals(0, next.changes().length());
        assertTrue(next.pending().isEmpty());
        assertEquals("n1", store.values(id).getString("old"));
    }

    public void testPeerWriteDuringPublicationSurvivesAnInterveningExchange() throws Exception {
        String id = store.save(null, SOURCE, true);
        var ids = java.util.Set.of(id);
        var sync = new ScriptValueSync();
        var first = sync.pending(store, ids, key -> true);
        sync.acknowledge(first.revision(), first.pending());
        var reply = new JSONObject();
        sync.write(store, id, new JSONObject().put("k", "{\"value\":1}"), new JSONArray(), reply);
        long written = store.valuesRevision();
        sync.awaitPublication(reply, written);
        store.changeValues(id, new JSONObject().put("k", "{\"value\":2}"), new JSONArray());
        var interim = sync.pending(store, ids, key -> true);
        assertEquals(0, interim.changes().length());
        sync.acknowledge(interim.revision(), interim.pending());
        sync.publish(written, delivered -> assertSame(reply, delivered));
        var next = sync.pending(store, ids, key -> true);
        assertEquals("{\"value\":2}", next.changes().getJSONObject(id).getString("k"));
    }

    public void testConcurrentRevertAndDeletionReachWriterWithAnOlderSnapshot() throws Exception {
        String id = store.save(null, SOURCE, true);
        var ids = java.util.Set.of(id);
        var sync = new ScriptValueSync();
        String zero = "{\"value\":0}", one = "{\"value\":1}";
        store.changeValues(id, new JSONObject().put("counter", zero), new JSONArray());
        var initial = sync.pending(store, ids, key -> true);
        // A peer writes while the first exchange is in flight.
        store.changeValues(id, new JSONObject().put("peer", one), new JSONArray());
        sync.acknowledge(initial.revision(), initial.pending());
        var reply = new JSONObject();
        sync.write(store, id, new JSONObject().put("counter", one).put("temporary", one),
                new JSONArray(), reply);
        long written = store.valuesRevision();
        sync.awaitPublication(reply, written);
        store.changeValues(id, new JSONObject().put("counter", zero), new JSONArray().put("temporary"));
        sync.publish(written, delivered -> assertSame(reply, delivered));
        var next = sync.pending(store, ids, key -> true);
        var changes = next.changes().getJSONObject(id);
        assertEquals(one, changes.getString("peer"));
        assertEquals(zero, changes.getString("counter"));
        assertSame(JSONObject.NULL, changes.get("temporary"));
        sync.acknowledge(next.revision(), next.pending());
        assertEquals(0, sync.pending(store, ids, key -> true).changes().length());
    }

    public void testReenabledSiteReceivesMissedValuesWithoutAnotherWrite() throws Exception {
        String id = store.save(null, SOURCE, true);
        var ids = java.util.Set.of(id);
        java.util.function.Predicate<String> allowed =
                key -> store.runnable(store.find(key), "https://example.test/");
        var sync = new ScriptValueSync();
        var initial = new JSONObject().put("shared", "{\"value\":1}").put("removed", "{\"value\":true}");
        store.changeValues(id, initial, new JSONArray());
        var first = sync.pending(store, ids, allowed);
        assertEquals(initial.getString("shared"), first.changes().getJSONObject(id).getString("shared"));
        sync.acknowledge(first.revision(), first.pending());

        store.policy("site:example.test", false);
        store.changeValues(id, new JSONObject().put("shared", "{\"value\":2}"), new JSONArray().put("removed"));
        var skipped = sync.pending(store, ids, allowed);
        assertEquals(0, skipped.changes().length());
        sync.acknowledge(skipped.revision(), skipped.pending());

        store.policy("site:example.test", true);
        var resumed = sync.pending(store, ids, allowed);
        assertTrue("The next exchange must include the missed update", resumed.changes().has(id));
        var changes = resumed.changes().getJSONObject(id);
        assertEquals("{\"value\":2}", changes.getString("shared"));
        assertSame(JSONObject.NULL, changes.get("removed"));
        sync.acknowledge(resumed.revision(), resumed.pending());
        assertEquals(0, sync.pending(store, ids, allowed).changes().length());
    }

    public void testLargeStoreSurvivesCompactionUndoAndBackup() throws Exception {
        String id = store.save(null, SOURCE, true);
        JSONObject values = new JSONObject();
        for (int i = 0; i < 100_000; i++) values.put("key" + i, "btrue");
        store.changeValues(id, values, null);
        String first = store.valuesText(id);
        for (int i = 0; i < 70; i++) {
            var patch = store.changeValues(id, new JSONObject().put("key0", "s" + i), null);
            assertEquals(1, patch.length());
            assertEquals("s" + i, patch.getString("key0"));
        }
        assertFalse(first.equals(store.valuesText(id)));
        store.changeValues(id, new JSONObject().put("__proto__", "s中文").put("key1", "{}"),
                new JSONArray().put("key2").put("key2"));
        store.changeValues(id, new JSONObject().put("key1", "bfalse"), null);
        store.close();
        store = new ScriptStore(getContext(), DB);
        JSONObject actual = store.values(id);
        assertEquals(100_000, actual.length());
        assertEquals("s69", actual.getString("key0"));
        assertEquals("bfalse", actual.getString("key1"));
        assertFalse(actual.has("key2"));
        assertEquals("s中文", actual.getString("__proto__"));
        assertEquals("btrue", actual.getString("key99999"));
        assertTrue(actual.toString().endsWith("\"key1\":\"bfalse\"}"));
        String backup = store.backup();
        try (var deleted = store.deleteForUndo(id)) {
            assertEquals(0, store.values(id).length());
            deleted.restore();
        }
        assertEquals(actual.toString(), store.valuesText(id));
        store.changeValues(id, new JSONObject().put("key0", "sdiscard"), null);
        store.restore(backup);
        assertEquals(actual.toString(), store.valuesText(id));
    }

    public void testMigrationPeerEditsAndFailedJournalWrite() throws Exception {
        String id = store.save(null, SOURCE.replace("// @match", "// @grant GM_getValue\n// @match"), true);
        var db = store.getWritableDatabase();
        db.execSQL("DROP TABLE script_value_changes");
        db.execSQL("INSERT INTO script_values VALUES (?,?)",
                new Object[]{id, new JSONObject().put("a", "n1").put("b", "n2").toString()});
        db.setVersion(9);
        store.close();
        store = new ScriptStore(getContext(), DB);
        assertEquals("n1", store.values(id).getString("a"));
        try (var peer = new ScriptStore(getContext(), DB)) {
            peer.changeValues(id, new JSONObject().put("a", "n3"), null);
            store.changeValues(id, new JSONObject().put("b", "n4"), null);
            assertEquals("n3", store.values(id).getString("a"));
        }
        var before = store.valuesText(id);
        var published = store.registrationValues(store.find(id));
        long revision = store.valuesRevision();
        db = store.getWritableDatabase();
        db.execSQL("CREATE TRIGGER reject_edit BEFORE INSERT ON script_value_changes "
                + "BEGIN SELECT RAISE(ABORT,'failure'); END");
        try {
            store.changeValues(id, new JSONObject().put("a", "n5"), null);
            fail("failed journal write accepted");
        } catch (android.database.sqlite.SQLiteException expected) { }
        try {
            store.changeValues(id, new JSONObject().put("a", "n6").put("b", "n7"), null);
            fail("failed snapshot accepted");
        } catch (android.database.sqlite.SQLiteException expected) { }
        db.execSQL("DROP TRIGGER reject_edit");
        assertEquals(revision, store.valuesRevision());
        assertEquals(published, store.registrationValues(store.find(id)));
        assertEquals(before, store.valuesText(id));
        store.close();
        store = new ScriptStore(getContext(), DB);
        assertEquals(before, store.valuesText(id));
    }

}
