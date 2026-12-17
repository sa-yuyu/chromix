package io.github.chromix.script;

import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.File;
import java.io.RandomAccessFile;

@SuppressWarnings("deprecation")
public final class ScriptStartupCacheDeviceTest extends AndroidTestCase {
    private static final String SOURCE = "// ==UserScript==\n// @name cache\n// @run-at document-start\n"
            + "// @match https://example.test/*\n// @require https://example.test/lib.js\n// ==/UserScript==\n"
            + "const s = '中文\\\\x';";

    public void testStaticPrefixKeepsLiveValuesAndFallback() throws Exception {
        try (ScriptStore store = new ScriptStore(getContext(), null)) {
            ScriptStore.Entry entry = store.find(store.save(null, SOURCE, true));
            ScriptStartupCache cache = new ScriptStartupCache();
            cache.prepare(getContext(), store);
            assertNull(cache.take(entry));
            JSONObject assets = new JSONObject().put("format", ScriptDependencies.CACHE_FORMAT)
                    .put("requires", new JSONArray().put("中文\n\"\\\u2028" )).put("resources", new JSONObject());
            store.cacheAssets(entry, assets);
            for (int value = 1; value <= 2; value++) {
                cache.prepare(getContext(), store);
                String prefix = cache.take(entry);
                assertNotNull(prefix);
                assertNull(cache.take(entry));
                JSONObject dynamic = new JSONObject().put("values", new JSONObject().put("counter", value))
                        .put("environmentError", "测试").put("disabledSites", new JSONArray().put("example.test"));
                String argument = ScriptStartupCache.argument(prefix, dynamic);
                JSONObject decoded = new JSONObject((String) new JSONTokener(argument).nextValue());
                assertEquals(SOURCE, decoded.getString("source"));
                assertEquals(assets.getJSONArray("requires").toString(), decoded.getJSONArray("requires").toString());
                assertEquals(value, decoded.getJSONObject("values").getInt("counter"));
                assertEquals("测试", decoded.getString("environmentError"));
                assertEquals("example.test", decoded.getJSONArray("disabledSites").getString(0));
            }
            store.save(entry.id, SOURCE + "\n// changed", true);
            cache.prepare(getContext(), store);
            assertNull(cache.take(store.find(entry.id)));
        }
    }

    public void testStartupClearsCacheAfterLastScriptDisabled() throws Exception {
        File root = java.nio.file.Files.createTempDirectory(getContext().getCacheDir().toPath(), "startup").toFile();
        File dir = new File(root, "chromix-script-v1");
        File stale = new File(dir, "stale.bin");
        android.content.Context context = new android.content.ContextWrapper(getContext()) {
            @Override public File getCacheDir() { return root; }
        };
        try (ScriptStore store = new ScriptStore(getContext(), null)) {
            String id = store.save(null, SOURCE, true);
            store.enable(id, false);
            assertTrue(store.allowed("global"));
            assertTrue(dir.mkdir());
            assertTrue(stale.createNewFile());
            ScriptEarlyRuntime runtime = new ScriptEarlyRuntime(store, null, new JSONObject());
            try {
                runtime.prepareStartup(context);
                long deadline = android.os.SystemClock.uptimeMillis() + 3000;
                while (stale.exists() && android.os.SystemClock.uptimeMillis() < deadline) Thread.sleep(20);
                assertFalse(stale.exists());
            } finally { runtime.close(); }
        } finally {
            stale.delete();
            dir.delete();
            root.delete();
        }
    }

    public void testRejectStaleCorruptAndOversized() throws Exception {
        File f = File.createTempFile("startup", ".bin", getContext().getCacheDir());
        try {
            ScriptStore.Entry entry = new ScriptStore.Entry("one", SOURCE, true);
            byte[] key = ScriptStartupCache.key(entry, "one");
            ScriptStartupCache.write(f, key, "abc");
            assertEquals("abc", ScriptStartupCache.read(f, key, 3));
            assertNull(ScriptStartupCache.read(f, key, 2));
            assertNull(ScriptStartupCache.read(f, ScriptStartupCache.key(entry, "two"), 3));
            try (RandomAccessFile out = new RandomAccessFile(f, "rw")) {
                out.seek(out.length() - 1);
                out.write(0);
            }
            assertNull(ScriptStartupCache.read(f, key, 3));
        } finally { f.delete(); }
    }
}
