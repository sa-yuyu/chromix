package io.github.chromix.script;

import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ScriptStoreIsolationDeviceTest extends AndroidTestCase {
    public void testIndependentStoresAndNativeDiagnostics() throws Exception {
        try (ScriptStore first = new ScriptStore(getContext(), null); ScriptStore second = new ScriptStore(getContext(), null)) {
            String source = "// ==UserScript==\n// @name unrelated\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
            String id = first.save(null, source, false);
            String before = first.backup();
            nativeChecks(getContext(), second);
            assertTrue(second.all().isEmpty()); assertNull(second.find(id));
            assertEquals(before, first.backup()); assertFalse(first.find(id).enabled);
        }
    }

    private static void nativeChecks(android.content.Context context, ScriptStore isolated) throws Exception {
        String source = "// ==UserScript==\n// @name 内置规则验证\n// @namespace store-isolation\n"
                + "// @include /^https:\\/\\/example\\.test\\/items\\/\\d+(?:#.*)?$/\n// @exclude /#private$/\n// ==/UserScript==\nvoid 0;";
        String id = isolated.save(null, source, true);
        String allowed = "https://example.test/items/42#public", excluded = "https://example.test/items/42#private";
        require(isolated.runnable(isolated.find(id), allowed), "正则 include 未匹配");
        require(!isolated.runnable(isolated.find(id), excluded), "exclude 未优先处理片段");
        isolated.addExclusion(id, "/#public$/");
        require(!isolated.runnable(isolated.find(id), allowed), "自定义排除未生效");
        isolated.save(id, source + "\n// 更新", true);
        require(!isolated.runnable(isolated.find(id), allowed), "源码更新丢失自定义排除");
        isolated.changeValues(id, new JSONObject().put("key", "{\"value\":42}"), new JSONArray());
        String backup = isolated.backup();
        try (ScriptStore restored = new ScriptStore(context, null)) {
            restored.restore(backup);
            require(restored.find(id).script.source.equals(source + "\n// 更新"), "备份源码变化");
            require(!restored.runnable(restored.find(id), allowed), "备份排除丢失");
            require(Integer.valueOf(42).equals(new JSONObject(restored.values(id).getString("key")).get("value")), "备份 GM 数据丢失");
            String before = restored.backup();
            try { restored.restore("{}"); throw new IllegalStateException("无效备份意外通过"); }
            catch (IllegalArgumentException | org.json.JSONException expected) { require(before.equals(restored.backup()), "无效备份改变原数据"); }
        }
        isolated.removeExclusion(id, "/#public$/");
        require(isolated.runnable(isolated.find(id), allowed), "删除排除未恢复匹配"); isolated.delete(id);
    }

    private static void require(boolean condition, String message) {
        assertTrue(message, condition);
    }
}
