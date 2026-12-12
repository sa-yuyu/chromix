package io.github.chromix.adblock;

import android.test.AndroidTestCase;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

public final class RustFilterDeviceTest extends AndroidTestCase {
    public void testResponseInterceptionFollowsParsedCsp() throws Exception {
        var config = AdBlockConfig.defaults().toJson();
        String[] cases = {"! comment csp=1\n||example.test/path?csp=1", "||example.test^$csp=test,image",
                "||example.test^$CSP=script-src 'none'", "||example.test^$cSp=script-src 'none'"};
        for (int i = 0; i < cases.length; i++) {
            try (var engine = new AdBlockEngine(getContext().getApplicationInfo(), new AdBlockListDirectives())) {
                engine.prepare(config, new JSONArray().put(new JSONObject().put("id", "user-rules").put("text", cases[i])), null);
                assertEquals(i >= 2, engine.hasResponseModifiers());
                JSONArray patterns = AdBlockSession.fetchEnableParams(engine, true).getJSONArray("patterns");
                assertEquals(i >= 2 ? 2 : 1, patterns.length());
                assertEquals(1, AdBlockSession.fetchEnableParams(engine, false).getJSONArray("patterns").length());
                if (i < 2) continue;
                assertEquals("Response", patterns.getJSONObject(1).getString("requestStage"));
                assertEquals("Document", patterns.getJSONObject(1).getString("resourceType"));
                JSONObject request = new JSONObject().put("url", "https://example.test/a").put("type", "main_frame")
                        .put("originURL", "https://example.test/").put("topURL", "https://example.test/");
                assertEquals("script-src 'none'", engine.match(request, false).get(2, TimeUnit.SECONDS)
                        .getJSONObject("responseModifiers").getJSONArray("csp").getString(0));
            }
        }
    }

    public void testReplaceQueryAndClose() throws Exception {
        AdBlockNative.verifyInHost(getContext().getApplicationInfo());
    }

    public void testMissingCosmeticSurveyFields() throws Exception {
        try (AdBlockEngine engine = new AdBlockEngine(getContext().getApplicationInfo(), new AdBlockListDirectives())) {
            JSONArray lists = new JSONArray().put(new JSONObject().put("id", "user-rules")
                    .put("text", "example.test##.fixed\n##.banner\n###sponsor"));
            engine.prepare(AdBlockConfig.defaults().toJson(), lists, null);
            JSONObject page = new JSONObject().put("url", "https://example.test/");
            assertTrue(css(engine, page).contains(".fixed{"));
            page.put("classes", new JSONArray().put("banner"));
            assertTrue(css(engine, page).contains(".banner{"));
            page.remove("classes");
            page.put("ids", new JSONArray().put("sponsor"));
            assertTrue(css(engine, page).contains("#sponsor{"));
        }
    }

    private static String css(AdBlockEngine engine, JSONObject page) throws Exception {
        return engine.cosmetic(page).get(5, TimeUnit.SECONDS).getJSONArray("css").getString(0);
    }

    public void testSnapshotPreservesIncludedRuleAttributionAndResources() throws Exception {
        var app = getContext().getApplicationInfo();
        var config = AdBlockConfig.defaults().toJson();
        String root = "https://list.example/main.txt", child = "https://list.example/child.txt";
        JSONObject doc = new JSONObject().put("url", child).put("finalURL", child)
                .put("text", "! comment\n||ads.example^\nexample.test##.fixed\nexample.test##+js(set-constant, probe, true)");
        JSONObject list = new JSONObject().put("id", root).put("finalURL", root).put("trusted", true)
                .put("text", "!#include child.txt").put("documents", new JSONArray().put(doc));
        java.io.File file = java.io.File.createTempFile("snapshot", ".bin", getContext().getCacheDir());
        try (var compiled = new AdBlockEngine(app, new AdBlockListDirectives());
             var restored = new AdBlockEngine(app, new AdBlockListDirectives())) {
            compiled.prepare(config, new JSONArray().put(list), null);
            compiled.saveSnapshot(file, "key");
            restored.restore(file, "key", config);
            JSONObject request = new JSONObject().put("url", "https://ads.example/a").put("type", "image")
                    .put("originURL", "https://example.test/").put("topURL", "https://example.test/");
            JSONObject result = restored.match(request, true).get(5, TimeUnit.SECONDS);
            assertEquals("block", result.getString("action"));
            JSONObject origin = result.getJSONArray("origins").getJSONObject(0);
            assertEquals(child, origin.getString("resource"));
            assertEquals(2, origin.getInt("line"));
            assertTrue(css(restored, new JSONObject().put("url", "https://example.test/")).contains(".fixed{"));
            assertTrue(restored.scriptletsForUrl("http://example.test:8080/Case/Page?x=1").get().getString("MAIN").contains("probe"));
        } finally {
            file.delete();
        }
    }
}
