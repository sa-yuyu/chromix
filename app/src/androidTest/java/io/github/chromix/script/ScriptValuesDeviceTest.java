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
        String value = "容量😀".repeat(300000), longKey = "键".repeat(600);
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
}
