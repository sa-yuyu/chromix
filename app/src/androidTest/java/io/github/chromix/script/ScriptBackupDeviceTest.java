// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.test.AndroidTestCase;
import io.github.chromix.core.BackupArchive.Part;
import java.io.ByteArrayInputStream;
import java.util.EnumSet;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.github.chromix.script.ScriptStore.RestoreMode.MERGE;

public final class ScriptBackupDeviceTest extends AndroidTestCase {
    private static final String DB = "script-restore-test.db";
    private static final String SOURCE = "// ==UserScript==\n// @name original\n// @namespace test\n"
            + "// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
    private static final String LOCAL = "https://example.test/local/*";
    private static final String INCOMING = "https://example.test/incoming/*";
    private static final EnumSet<Part> PARTS = EnumSet.of(Part.USERSCRIPTS);
    private ScriptStore store;

    @Override public void setUp() throws Exception {
        super.setUp();
        getContext().deleteDatabase(DB);
        store = new ScriptStore(getContext(), DB);
    }

    @Override public void tearDown() throws Exception {
        store.close();
        getContext().deleteDatabase(DB);
        super.tearDown();
    }

    private void reopen() {
        store.close();
        store = new ScriptStore(getContext(), DB);
    }

    private static ScriptStore.BackupPreview preview(ScriptStore source) throws Exception {
        return ScriptStore.inspectBackup(new ByteArrayInputStream(source.backup(PARTS)));
    }

    public void testMergeReadsCommittedChangesAfterPreviewDespiteWarmCaches() throws Exception {
        String id = store.save(null, SOURCE, true);
        store.changeValues(id, new JSONObject().put("shared", "{\"value\":{}}"), null);
        store.addExclusion(id, INCOMING);
        var plan = preview(store);
        try (var writer = new ScriptStore(getContext(), DB)) {
            writer.changeValues(id, new JSONObject().put("local", "nNaN").put("shared", "nInfinity"), null);
            writer.saveExclusions(id, List.of(LOCAL));
            writer.save(null, SOURCE.replace("original", "added"), false);
        }
        assertEquals(1, store.restore(plan, PARTS, MERGE));
        assertEquals(2, store.all().size());
        assertEquals("nNaN", store.values(id).getString("local"));
        assertEquals("{\"value\":{}}", store.values(id).getString("shared"));
        assertEquals(List.of(LOCAL, INCOMING), store.exclusions(id).rules);
        reopen();
        assertEquals("nNaN", store.values(id).getString("local"));
        assertEquals(List.of(LOCAL, INCOMING), store.exclusions(id).rules);
    }

    public void testExportAndMergeFollowRenamedScriptInDatabase() throws Exception {
        String id = store.save(null, SOURCE, true);
        var plan = preview(store);
        store.all();
        String renamed = SOURCE.replace("original", "renamed");
        try (var writer = new ScriptStore(getContext(), DB)) {
            writer.save(id, renamed, true);
        }
        JSONObject section = new JSONObject(store.backup()).getJSONObject("userscripts");
        assertEquals(renamed, section.getJSONArray("scripts").getJSONObject(0).getString("source"));
        assertEquals(1, store.restore(plan, PARTS, MERGE));
        reopen();
        assertEquals(2, store.all().size());
        assertEquals(renamed, store.find(id).script.source);
        assertEquals(SOURCE, store.all().get(1).script.source);
    }

    public void testMergeRemapsDataAndPoliciesByIdentityAndPreservesOrder() throws Exception {
        String first = store.save(null, SOURCE, true);
        String second = store.save(null, SOURCE.replace("original", "second"), true);
        store.addExclusion(first, LOCAL);
        store.changeValues(first, new JSONObject().put("keep", "{\"value\":{}}"), null);
        String updated = SOURCE + "\nvoid 1;";
        String other = SOURCE.replace("@namespace test", "@namespace other");
        JSONArray scripts = new JSONArray()
                .put(new JSONObject().put("id", second).put("source", updated).put("enabled", false)
                        .put("excludeMatch", new JSONArray().put(LOCAL).put(INCOMING)))
                .put(new JSONObject().put("id", first).put("source", other).put("enabled", true)
                        .put("values", new JSONObject().put("new", "nNaN")));
        JSONObject policies = new JSONObject().put("script:" + second + ":one.test", false)
                .put("script:" + first + ":two.test", false).put("site:global.test", false);
        var plan = ScriptStore.previewBackup(new JSONObject().put("format", "chrome-userscripts").put("version", 1)
                .put("scripts", scripts).put("policies", policies).toString());
        assertEquals(2, store.restore(plan, PARTS, MERGE));
        reopen();
        var entries = store.all();
        assertEquals(3, entries.size());
        assertEquals(first, entries.get(0).id);
        assertEquals(second, entries.get(1).id);
        String third = entries.get(2).id;
        assertEquals(other, entries.get(2).script.source);
        assertEquals(updated, entries.get(0).script.source);
        assertFalse(entries.get(0).enabled);
        assertEquals(List.of(LOCAL, INCOMING), store.exclusions(first).rules);
        assertEquals("{\"value\":{}}", store.values(first).getString("keep"));
        assertFalse(store.values(first).has("new"));
        assertEquals("nNaN", store.values(third).getString("new"));
        assertFalse(store.allowed("script:" + first + ":one.test"));
        assertTrue(store.allowed("script:" + second + ":one.test"));
        assertFalse(store.allowed("script:" + third + ":two.test"));
        assertTrue(store.allowed("script:" + first + ":two.test"));
        assertFalse(store.allowed("site:global.test"));
    }

    public void testOverflowRollsBackEarlierRowsAndLeavesRevisionsUnchanged() throws Exception {
        String id = store.save(null, SOURCE, true);
        JSONObject full = new JSONObject();
        full.put("k", "s" + "x".repeat(ScriptValues.MAX_TOTAL_BYTES - 2));
        store.changeValues(id, full, null);
        try (var incoming = new ScriptStore(getContext(), null)) {
            incoming.save(null, SOURCE.replace("original", "added"), true);
            String updated = incoming.save(null, SOURCE + "\nvoid 1;", false);
            incoming.changeValues(updated, new JSONObject().put("extra", "nNaN"), null);
            var plan = preview(incoming);
            var before = store.find(id);
            long scripts = store.scriptConfigurationRevision(), values = store.valuesRevision();
            try { store.restore(plan, PARTS, MERGE); fail("Over-quota merge accepted"); }
            catch (IllegalArgumentException expected) { }
            assertSame(before, store.find(id));
            assertEquals(scripts, store.scriptConfigurationRevision());
            assertEquals(values, store.valuesRevision());
        }
        reopen();
        assertEquals(1, store.all().size());
        assertEquals(SOURCE, store.find(id).script.source);
        assertTrue(store.find(id).enabled);
        assertEquals(1, store.values(id).length());
        assertEquals(full.getString("k"), store.values(id).getString("k"));
        assertFalse(store.values(id).has("extra"));
    }
}
