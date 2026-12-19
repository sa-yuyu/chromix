package io.github.chromix.script;

import android.test.AndroidTestCase;
import io.github.chromix.core.DevToolsWire;
import io.github.chromix.core.ScriptDevTools;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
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
                JSONObject dynamic = new JSONObject()
                        .put("environmentError", "测试").put("disabledSites", new JSONArray().put("example.test"));
                String values = new JSONObject().put("counter", value).put("special", SOURCE).toString();
                String argument = ScriptStartupCache.argument(prefix, dynamic, values);
                JSONArray arguments = new JSONArray("[" + argument + "]");
                JSONObject decoded = new JSONObject(arguments.getString(0));
                assertFalse(decoded.has("values"));
                JSONObject snapshot = new JSONObject(arguments.getString(1));
                assertEquals(SOURCE, decoded.getString("source"));
                assertEquals(assets.getJSONArray("requires").toString(), decoded.getJSONArray("requires").toString());
                assertEquals(value, snapshot.getInt("counter"));
                assertEquals(SOURCE, snapshot.getString("special"));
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

    private static ScriptDevTools offlineClient() throws Exception {
        var constructor = ScriptDevTools.class.getDeclaredConstructor(DevToolsWire.class);
        constructor.setAccessible(true);
        return constructor.newInstance((DevToolsWire) null);
    }

    public void testReconnectReplaysBridgeAndRoutesOnlyToLiveFrame() throws Exception {
        try (var store = new ScriptStore(getContext(), null);
             var first = offlineClient(); var next = offlineClient()) {
            var entry = store.find(store.save(null, SOURCE, true));
            var runtime = new ScriptEarlyRuntime(store, null, new JSONObject());
            try {
                // No tab owner, so these simulated CDP events cannot call into Chrome.
                var connection = runtime.new Connection(null, 1);
                connection.client = first;
                String url = "https://example.test/";
                var frames = connection.frames;
                frames.navigate("top", "", "doc", url, true);
                frames.created("", 1, "top", "context");
                var prepared = new ScriptEarlyRuntime.Prepared(entry, "content");
                var original = new ScriptEarlyRuntime.Handle(connection, prepared, "old", url,
                        frames.context("", 1), 42, false);
                connection.handles.add(original);
                var old = new ScriptEngine.Instance(null, original, url, true);
                old.sources.put(entry.id, SOURCE);
                var before = List.of(old);
                assertSame(old, ScriptEngine.mainMenuTarget(before, entry.id));
                frames.navigate("top", "", "away", url, true);
                assertTrue(original.archived());
                assertTrue(ScriptEngine.hasMainFrameChild(before, entry.id));
                assertNull(ScriptEngine.mainMenuTarget(before, entry.id));
                assertTrue(frames.navigate("top", "", "doc", url, true));
                assertSame(old, ScriptEngine.mainMenuTarget(before, entry.id));

                first.close();
                connection.resetForReconnect();
                assertTrue(original.retired);
                assertFalse(ScriptEngine.hasMainFrameChild(before, entry.id));
                assertNull(ScriptEngine.mainMenuTarget(before, entry.id));
                assertTrue(connection.handles.isEmpty());
                frames.clear();
                connection.client = next;
                frames.navigate("top", "", "doc", url, true);
                frames.created("", 2, "top", "context");
                JSONArray args = new JSONArray().put(new JSONObject().put("value", prepared.announce))
                        .put(new JSONObject().put("value", url)).put(new JSONObject().put("objectId", "new"))
                        .put(new JSONObject().put("value", 42));
                connection.event(new JSONObject().put("method", "Runtime.consoleAPICalled").put("params",
                        new JSONObject().put("type", "debug").put("executionContextId", 2).put("args", args)));
                assertEquals(1, connection.handles.size());
                var replay = connection.handles.get(0);
                assertEquals("new", replay.objectId);
                assertEquals(original.token, replay.token);
                var replacement = new ScriptEngine.Instance(null, replay, url, true);
                replacement.sources.put(entry.id, SOURCE);
                assertSame(replacement, ScriptEngine.mainMenuTarget(List.of(old, replacement), entry.id));
            } finally { runtime.close(); }
        }
    }

    public void testFrameRegistrationTracksScriptAndGlobalSwitches() throws Exception {
        String top = "https://unrelated.test/";
        String match = "https://example.test/";
        try (var store = new ScriptStore(getContext(), null)) {
            var runtime = new ScriptEarlyRuntime(store, null, new JSONObject());
            try {
                assertFalse(runtime.needsRegistration(top));
                String id = store.save(null, SOURCE, true);
                assertTrue(runtime.needsRegistration(top));
                assertFalse(runtime.hasEarlyMainScript(top));
                assertTrue(runtime.hasEarlyMainScript(match));
                store.enable(id, false);
                assertFalse(runtime.needsRegistration(top));
                store.enable(id, true);
                store.policy("global", false);
                assertFalse(runtime.needsRegistration(top));
                assertFalse(runtime.needsRegistration(match));
                store.policy("global", true);
                assertTrue(runtime.needsRegistration(top));
                store.save(id, SOURCE.replace("// @name", "// @noframes\n// @name"), true);
                assertFalse(runtime.needsRegistration(top));
                assertTrue(runtime.needsRegistration(match));
                store.policy("site:example.test", false);
                assertFalse(runtime.needsRegistration(match));
                store.save(id, SOURCE.replace("document-start", "document-end\n// @inject-into content"), true);
                assertFalse(runtime.needsRegistration(top));
            } finally { runtime.close(); }
        }
    }

    public void testPanelTracksLastLiveFrameAndKeepsMainSource() throws Exception {
        String top = "https://top.test/";
        String url = "https://example.test/";
        try (var store = new ScriptStore(getContext(), null); var client = offlineClient()) {
            var runtime = new ScriptEarlyRuntime(store, null, new JSONObject());
            try {
                var connection = runtime.new Connection(null, 1);
                connection.client = client;
                var frames = connection.frames;
                frames.navigate("top", "", "doc", top, true);
                var session = new ScriptEngine.Session(null, null, null, top);
                var main = new ScriptStore.Entry("main", SOURCE.replace("example.test", "top.test"), true);
                session.expectMain(main);
                var entry = new ScriptStore.Entry("child", SOURCE, true);
                var prepared = new ScriptEarlyRuntime.Prepared(entry, "content");
                for (int i = 1; i <= 2; i++) {
                    String id = "child" + i;
                    frames.navigate(id, "top", id, url, false);
                    frames.created("", i, id);
                    session.register(new ScriptEarlyRuntime.Handle(connection, prepared, id, url,
                            frames.context("", i), i, false));
                }
                assertEquals(2, session.panelSources().size());
                frames.detached("child1", true);
                assertEquals(SOURCE, session.panelSources().get(entry.id));
                frames.navigate("top", "", "away", top, true);
                assertFalse(session.panelSources().containsKey(entry.id));
                assertTrue(frames.navigate("top", "", "doc", top, true));
                assertEquals(SOURCE, session.panelSources().get(entry.id));
                frames.destroyed("", 2);
                assertEquals(1, session.panelSources().size());
                assertEquals(main.script.source, session.panelSources().get(main.id));
            } finally { runtime.close(); }
        }
    }
}
