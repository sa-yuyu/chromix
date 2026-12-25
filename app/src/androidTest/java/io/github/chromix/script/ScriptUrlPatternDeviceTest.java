package io.github.chromix.script;

import android.os.Handler;
import android.os.Looper;
import android.test.AndroidTestCase;
import android.webkit.WebView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Runs actual exported programs in WebView; no Chrome data, network requests or module installation. */
public final class ScriptUrlPatternDeviceTest extends AndroidTestCase {
    private WebView web;
    private String matcher, bootstrap;

    private void main(Runnable action) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        new Handler(Looper.getMainLooper()).post(() -> {
            try { action.run(); done.complete(null); }
            catch (Throwable failure) { done.completeExceptionally(failure); }
        });
        done.get(5, TimeUnit.SECONDS);
    }

    private String resource(String name) throws Exception {
        try (InputStream input = getClass().getResourceAsStream("/io/github/chromix/" + name)) {
            assertNotNull(input);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] bytes = new byte[4096]; int size;
            while ((size = input.read(bytes)) != -1) out.write(bytes, 0, size);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    @Override public void setUp() throws Exception {
        super.setUp(); matcher = resource("url-pattern.js"); bootstrap = resource("early-bootstrap.js");
        CompletableFuture<Void> ready = new CompletableFuture<>();
        main(() -> {
            web = new WebView(getContext()); web.getSettings().setJavaScriptEnabled(true);
            web.setWebViewClient(new android.webkit.WebViewClient() {
                @Override public void onPageFinished(WebView view, String url) { ready.complete(null); }
            });
            web.loadData("<html><body></body></html>", "text/html", "UTF-8");
        });
        ready.get(8, TimeUnit.SECONDS);
    }
    @Override public void tearDown() throws Exception {
        if (web != null) main(() -> web.destroy());
        super.tearDown();
    }

    private String evaluate(String code) throws Exception {
        CompletableFuture<String> result = new CompletableFuture<>();
        main(() -> web.evaluateJavascript(code, result::complete));
        return result.get(8, TimeUnit.SECONDS);
    }

    public void testProgramsAgreeWithNativeAndBrowserRegex() throws Exception {
        String[] expressions = {"/^https?:\\/\\/(?:www\\.)?example\\.com\\//", "/[?&]id=\\d+/", "/#blocked$/",
                "/\\bcat\\b/", "/c\\Bat/", "/^[a-z]+$/", "/^[^a-z]+$/", "/^[A-z]+$/", "/^[a-]+$/",
                "/^[a&&b]+$/", "/^[[a]+$/", "/^\\x61\\u0042$/", "/^\\d+$/", "/^\\w+$/", "/^\\s$/", "/^.$/",
                "/^(ab|cd){2,3}?$/", "/^k$/", "/^s$/", "/[]/", "/^[^]$/", "//"};
        String[] values = {"https://example.com/", "https://www.example.com/PATH?id=42#BLOCKED", "https://other.test/",
                "ABcd", "cat", "éCAT!", "cats", "[A", "A&B", "A-", "[_]", "42", "٤٢", "é", "K", "ſ", "",
                "\n", "\ufeff", "\u0085", "\u2028"};
        JSONArray cases = new JSONArray();
        for (String expression : expressions) {
            ScriptUrlPattern compiled = new ScriptUrlPattern(expression);
            for (String value : values) cases.put(new JSONObject().put("rule", expression).put("value", value)
                    .put("program", new JSONObject(Map.of("p", compiled.program())).getJSONArray("p"))
                    .put("expected", compiled.matches(value)));
        }
        String check = "(() => { const match = " + matcher + "; const failures = []; for (const c of " + cases + ") {"
                + "const actual = match(c.program,c.value), reference = new RegExp(c.rule.slice(1,-1),'i').test(c.value);"
                + "if (actual !== c.expected || actual !== reference) failures.push(c.rule + ':' + JSON.stringify(c.value));"
                + "} return failures; })()";
        assertEquals("[]", evaluate(check));
    }

    public void testExportedMatcherDoesNotBacktrackAndRejectsMissingPrograms() throws Exception {
        ScriptUrlPattern compiled = new ScriptUrlPattern("/^(a+)+$/");
        JSONArray program = new JSONObject(Map.of("p", compiled.program())).getJSONArray("p");
        assertEquals("false", evaluate("(" + matcher + ")(" + program + ", 'a'.repeat(20000) + '!')"));
        assertEquals("true", evaluate("(() => { try { (" + matcher + ")(null,'a'); return false; } catch (_) { return true; } })()"));
    }

    public void testEarlyBootstrapHonorsRegexExclusionsBeforeRunningScript() throws Exception {
        UserScript script = UserScript.parse("// ==UserScript==\n// @name Early\n// @run-at document-start\n"
                + "// @include /^https:\\/\\/example\\.com\\//\n// @exclude /[?&]private=1/\n// ==/UserScript==");
        ScriptExclusions exclusions = new ScriptExclusions(java.util.List.of("/#blocked$/"));
        Map<String, int[][]> programs = script.regexPrograms(); programs.putAll(exclusions.regexPrograms());
        JSONObject config = new JSONObject().put("info", new JSONObject(script.info()))
                .put("excludeMatch", new JSONArray(exclusions.rules)).put("disabledSites", new JSONArray())
                .put("regexPrograms", new JSONObject(programs));
        for (String address : new String[]{"https://example.com/PUBLIC", "https://example.com/a?private=1", "https://example.com/a#BLOCKED", "https://other.test/"}) {
            assertEquals(Boolean.toString(script.matches(address) && !exclusions.matches(address)), evaluate(prefix(config, address)));
        }
        config.put("regexPrograms", new JSONObject());
        assertEquals("false", evaluate(prefix(config, "https://example.com/public")));
    }

    private String prefix(JSONObject config, String address) {
        // Keep the complete bootstrap, including its arguments. Stub only the runtime.
        String gate = bootstrap.replace("__PAGE_WORLD__", "false")
                .replace("__EARLY_MODE__", "true")
                .replace("__PLAIN_POPUP__", "false")
                .replace("__OPENED_WITH_OPENER__", "false")
                .replace("__WAKE_BINDING__", "\"\"")
                .replace("__ANNOUNCE__", "\"\"")
                .replace("__RUNTIME__", "({start(){globalThis.__eligible = true;}})")
                .replace("__PAGE_PRIM_KEY__", "\"\"")
                .replace("__PAGE_STAGE_SECRET__", "\"\"")
                .replace("__URL_PATTERN__", matcher)
                .replace("__SCRIPT_CONFIG__", ScriptStartupCache.argument(null, config, null));
        return "(() => { globalThis.__eligible = false; const window = {}, top = window, location = new URL("
                + JSONObject.quote(address) + ");" + gate + "; return globalThis.__eligible; })()";
    }
}
