package io.github.chromix.script;



import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.ModuleLog;
import android.content.ClipData;
import android.content.ClipboardManager;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** Native witnesses for a single isolated test run. No HTTP commands or public GM API. */
final class ScriptBrowserDiagnostics implements AutoCloseable {
    static final String TEXT = "Chrome Userscripts clipboard 中文 😀";
    static final String HTML = "<b>Chrome Userscripts clipboard 中文 😀</b>";
    private final ScriptStore store;
    private final String script;
    private final ScriptEngine engine;
    private final ModuleLog log;
    private final boolean system;
    private final List<Object> tabs = new ArrayList<>();
    private final java.util.Set<String> notificationTags = new java.util.HashSet<>();
    private android.app.NotificationManager notificationManager;
    private ClipboardManager clipboard;
    private ClipData previous;
    private boolean captured;
    private long ownedTimestamp = -1;
    private int completed;
    private boolean leaveNoticeSeen;

    ScriptBrowserDiagnostics(ScriptStore store, String script, ScriptEngine engine, ModuleLog log, boolean system) {
        this.store = store; this.script = script; this.engine = engine; this.log = log; this.system = system;
    }
    void opened(String owner, Object tab) { if (script.equals(owner)) tabs.add(tab); }
    void published(String owner, String tag) { if (script.equals(owner)) notificationTags.add(tag); }
    void clipboardWritten(String owner) {
        if (!script.equals(owner) || !captured) return;
        ClipData clip = clipboard.getPrimaryClip();
        if (ownClip(clip)) ownedTimestamp = clip.getDescription().getTimestamp();
    }
    private List<String> notificationTexts(Object contents) throws Exception {
        if (notificationManager == null) notificationManager = ScriptBrowser.activity(contents)
                .getSystemService(android.app.NotificationManager.class);
        if (notificationManager == null) throw new IllegalStateException("系统通知不可用");
        List<String> result = new ArrayList<>();
        // Retain this run's published tags after deletion to detect notifications left on screen.
        for (android.service.notification.StatusBarNotification active : notificationManager.getActiveNotifications())
            if (active.getId() == 1 && notificationTags.contains(active.getTag()))
                result.add(String.valueOf(active.getNotification().extras.getCharSequence(android.app.Notification.EXTRA_TEXT)));
        return result;
    }

    void poll(Object contents, JSONObject values) throws Exception {
        Object decoded = ScriptSelfTest.decoded(values, "__browserProbe");
        if (!(decoded instanceof JSONObject request)) return;
        int sequence = request.optInt("sequence");
        if (sequence <= completed || sequence > 1000) return;
        String op = request.optString("op");
        boolean ready; String error = null;
        try { ready = inspect(contents, op); }
        catch (Exception failure) { ready = true; error = failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage()); }
        if (!ready) return; // Android notification publication and native queues are asynchronous.
        JSONObject reply = new JSONObject().put("sequence", sequence).put("ok", error == null)
                .put("detail", error == null ? "" : error);
        store.changeValues(script, new JSONObject().put("__browserReply", new JSONObject().put("value", reply).toString()), null);
        completed = sequence;
    }

    private boolean inspect(Object contents, String op) throws Exception {
        if ((op.startsWith("clipboard:") || op.startsWith("notice:")) && !system)
            throw new IllegalStateException("本轮未启用系统交互");
        return switch (op) {
            case "tab:first" -> tabs.size() == 1 && !ScriptBrowser.closed(tabs.get(0));
            case "tab:first-closed" -> tabs.size() == 1 && ScriptBrowser.closed(tabs.get(0));
            case "tab:second" -> tabs.size() == 2 && ScriptBrowser.closed(tabs.get(0)) && !ScriptBrowser.closed(tabs.get(1));
            case "tab:external-close" -> {
                if (tabs.size() != 2) throw new IllegalStateException("未创建对照标签页");
                ScriptBrowser.close(tabs.get(1)); yield ScriptBrowser.closed(tabs.get(1));
            }
            case "tab:all-closed" -> tabs.size() == 2 && tabs.stream().allMatch(ScriptBrowser::closed);
            case "log" -> validLogs(log.recent(ModuleLog.Source.SCRIPT));
            case "clipboard:begin" -> {
                if (!captured) {
                    if (!ScriptBrowser.activity(contents).hasWindowFocus())
                        throw new IllegalStateException("请保持测试页在前台再运行剪贴板测试");
                    clipboard = ScriptBrowser.activity(contents).getSystemService(ClipboardManager.class);
                    if (clipboard == null) throw new IllegalStateException("系统剪贴板不可用");
                    previous = clipboard.getPrimaryClip(); captured = true; ownedTimestamp = -1;
                }
                yield true;
            }
            case "clipboard:text" -> clipboardMatches(false);
            case "clipboard:html" -> clipboardMatches(true);
            case "clipboard:restore" -> { restoreClipboard(); yield true; }
            case "notice:first", "notice:second", "notice:timeout", "notice:click" ->
                    notificationTexts(contents).equals(List.of("Chrome Userscripts " + op.substring(7)));
            case "notice:leave" -> {
                leaveNoticeSeen = notificationTexts(contents).equals(List.of("Chrome Userscripts leave"));
                yield leaveNoticeSeen;
            }
            case "notice:after-reload" -> {
                if (!leaveNoticeSeen) throw new IllegalStateException("离页前未确认通知存在");
                yield notificationTexts(contents).isEmpty();
            }
            case "notice:empty" -> notificationTexts(contents).isEmpty();
            default -> throw new IllegalArgumentException("未知的内置测试检查");
        };
    }

    /** Exact count also rejects duplicated transport delivery. Only diagnostic output is inspected. */
    static boolean validLogs(List<ModuleLog.Entry> entries) {
        List<String> output = new ArrayList<>();
        for (ModuleLog.Entry entry : entries) if (entry.context().equals("GM_log")) {
            int separator = entry.details().indexOf("\n\n");
            output.add(separator < 0 ? entry.details() : entry.details().substring(separator + 2));
        }
        String large = "selftest-large " + "x".repeat(10000), suffix = "… [truncated]";
        return output.size() == 3 && output.contains("selftest-plain")
                && output.contains("{\"selftest\":\"中文😀\"}")
                && output.contains(large.substring(0, 8192 - suffix.length()) + suffix);
    }

    private boolean clipboardMatches(boolean html) {
        if (!captured) throw new IllegalStateException("未保存原剪贴板");
        ClipData clip = clipboard.getPrimaryClip();
        if (!ownClip(clip)) return false;
        if (ownedTimestamp != clip.getDescription().getTimestamp()) return false;
        return html ? HTML.equals(clip.getItemAt(0).getHtmlText()) && clip.getDescription().hasMimeType("text/html")
                : TEXT.equals(String.valueOf(clip.getItemAt(0).getText())) && clip.getItemAt(0).getHtmlText() == null
                        && clip.getDescription().hasMimeType("text/plain");
    }
    private static boolean ownClip(ClipData clip) {
        return clip != null && clip.getItemCount() == 1 && "内置自动测试".equals(String.valueOf(clip.getDescription().getLabel()))
                && (TEXT.equals(String.valueOf(clip.getItemAt(0).getText())) || HTML.equals(clip.getItemAt(0).getHtmlText()));
    }
    private void restoreClipboard() {
        if (!captured) return;
        ClipData current = clipboard.getPrimaryClip();
        // Do not replace a clipboard changed by the user or another application during the run.
        if (ownClip(current) && (ownedTimestamp < 0 || ownedTimestamp == current.getDescription().getTimestamp())) {
            if (previous == null) clipboard.clearPrimaryClip(); else clipboard.setPrimaryClip(previous);
        }
        previous = null; captured = false;
    }
    @Override public void close() {
        try { restoreClipboard(); }
        finally {
            engine.tabObserver = null; engine.clipboardObserver = null; engine.notificationObserver = null;
            if (notificationManager != null) for (String tag : notificationTags) notificationManager.cancel(tag, 1);
            notificationTags.clear();
            for (Object tab : tabs) try { ScriptBrowser.close(tab); } catch (Exception ignored) { }
            tabs.clear(); log.close();
        }
    }
}
