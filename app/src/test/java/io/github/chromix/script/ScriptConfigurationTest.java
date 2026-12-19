package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public final class ScriptConfigurationTest {
    private static final String HEADER = "// ==UserScript==\n// @name sample\n// @version 1\n// @match https://example.test/*\n";
    private static final String END = "// ==/UserScript==";

    private static JSONObject config(ScriptStore.Entry entry) throws Exception {
        return ScriptConfiguration.build(entry, new JSONObject()
                .put("requires", new JSONArray()).put("resources", new JSONObject()));
    }

    @Test public void metaUsesTheParsedBlockEvenWhenCommentsMentionDelimiters() throws Exception {
        String header = HEADER.replace("\n", "\r\n") + "// @description Example " + END + "\r\n  " + END;
        for (String prefix : List.of("/* See " + END + " below */\n", "// Example // ==UserScript==\n",
                "\uFEFF/* // ==UserScript==\r\n" + END + " */  ")) {
            String source = prefix + header + "  \r\nvoid 0;";
            JSONObject config = config(new ScriptStore.Entry("id", source, true));
            assertEquals(header, config.getString("meta"));
            assertEquals(source.replace("\uFEFF", ""), config.getString("source"));
        }
    }

    @Test public void updatePreferenceIsIndependentOfActualCheckAddressAndOptOut() throws Exception {
        String origin = "https://example.test/original.user.js";
        String download = "https://example.test/actual.user.js";
        String meta = "https://example.test/actual.meta.js";
        String fromDownload = "// @downloadURL " + download + "\n";
        String fromMeta = "// @updateURL " + meta + "\n";
        for (String[] row : new String[][]{
                {"", fromDownload, download}, {origin, fromDownload, download},
                {origin, "", origin}, {"", fromMeta, meta}, {origin, fromMeta + fromDownload, meta},
                {origin, fromMeta + "// @downloadURL NONE\n", ""}, {origin, "// @downloadURL none\n", ""},
                {origin, "// @updateURL none\n" + fromDownload, ""},
                {origin, "// @updateURL none\n// @downloadURL none\n", ""}, {"", "", ""}}) {
            var entry = new ScriptStore.Entry("id", HEADER + row[1] + END, true, row[0]);
            List<String> requests = new ArrayList<>();
            new ScriptRemote(url -> { requests.add(url); return HEADER + END; }).check(entry.script, entry.sourceUrl);
            assertEquals(row[2].isEmpty() ? List.of() : List.of(row[2]), requests);
            JSONObject configuration = config(entry);
            assertFalse(configuration.has("updateUrl"));
            assertTrue(configuration.getBoolean("willUpdate"));
            JSONObject options = configuration.getJSONObject("info").getJSONObject("options");
            assertTrue(options.getBoolean("check_for_updates"));
            assertEquals(JSONObject.NULL, options.get("run_at"));
            assertTrue(options.getJSONObject("override").getBoolean("merge_matches"));
        }
    }

    @Test public void invalidUpdateMetadataCannotPreventInjection() throws Exception {
        for (String extra : List.of("// @downloadURL file:///tmp/sample\n",
                "// @updateURL https://example.test/one\n// @updateURL https://example.test/two\n")) {
            var entry = new ScriptStore.Entry("id", HEADER + extra + END, true, "https://example.test/original");
            assertTrue(config(entry).getBoolean("willUpdate"));
            assertThrows(IllegalArgumentException.class, () ->
                    new ScriptRemote(url -> { throw new AssertionError(); }).check(entry.script, entry.sourceUrl));
        }
    }
}
