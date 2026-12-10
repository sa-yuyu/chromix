package io.github.chromix.adblock;

import android.test.AndroidTestCase;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

public final class RustFilterDeviceTest extends AndroidTestCase {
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
}
