package io.github.chromix.core;

import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;

/** Protocol serialization only; no browser, installed scripts or production database. */
public final class ScriptSourceDeviceTest extends AndroidTestCase {
    public void testUnicodeSurvivesBothJsonLayersAndProtocolSourceIsAscii() throws Exception {
        String original = "// 中文注释 😀\nconst 名称='中文';\nconst escaped='\\u4e2d';\n"
                + "const pattern=/中文/u;\nconst template=`模板${名称}`;\n//\u2028\u2029\ud800";
        JSONObject config = new JSONObject().put("source", original)
                .put("requires", new JSONArray().put("const 依赖='内容';"))
                .put("values", new JSONObject().put("名称", "测试😀"));
        String literal = ScriptSource.asciiJson(JSONObject.quote(config.toString()));
        String source = "const config=JSON.parse(" + literal + ");";
        JSONObject message = new JSONObject().put("id", 1).put("method", "Page.addScriptToEvaluateOnNewDocument")
                .put("params", new JSONObject().put("source", source).put("runImmediately", false));
        String decodedSource = new JSONObject(message.toString()).getJSONObject("params").getString("source");
        assertEquals(source, ScriptSource.requireAscii(decodedSource));
        String restoredJson = new JSONArray("[" + literal + "]").getString(0);
        JSONObject restored = new JSONObject(restoredJson);
        assertEquals(original, restored.getString("source"));
        assertEquals(config.toString(), restored.toString());
    }

    public void testOuterProtocolEscapingAloneDoesNotFixTheUnicodeSource() throws Exception {
        String source = "const text='中文';";
        String outer = ScriptSource.asciiJson(new JSONObject().put("source", source).toString());
        String decoded = new JSONObject(outer).getString("source");
        assertEquals(source, decoded);
        try { ScriptSource.requireAscii(decoded); fail("Escaping only the transport hid raw Unicode"); }
        catch (IllegalStateException expected) { }
    }
}
