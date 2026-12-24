// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Structured, partitioned module log with severity levels, native bridge events,
 * sliding-window error aggregation, paginated queries, and .log diagnostic export.
 */
public final class ModuleLog implements AutoCloseable {
    public static final int LIMIT_EVENTS = 500;
    public static final int LIMIT_REQUESTS = 2000;
    public static final int LIMIT_OUTPUTS = 300;
    public static final int LIMIT_OUTPUT_CHARS = 256 * 1024;
    public static final long MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;

    public enum Source {
        MODULE("模块"), NATIVE("原生桥"), SCRIPT("用户脚本"), ADBLOCK("广告拦截");
        public final String label;
        Source(String label) { this.label = label; }
    }

    public enum Level {
        ERROR("错误"), WARN("警告"), INFO("信息"), DEBUG("调试");
        public final String label;
        Level(String label) { this.label = label; }
    }

    public enum Kind { EVENT, ERROR, REQUEST, OUTPUT }

    public enum Scope { MODULE, NETWORK, SCRIPT }

    public record Filter(Scope scope, String scriptId, Source source, Level level, Kind kind,
                         String keyword, RequestStatus status, String resourceType) {
        public Filter(Scope scope, String scriptId, Source source, Level level, Kind kind, String keyword) {
            this(scope, scriptId, source, level, kind, keyword, null, null);
        }
        public Filter(Scope scope, String scriptId, Source source, Level level, Kind kind,
                      String keyword, RequestStatus status) {
            this(scope, scriptId, source, level, kind, keyword, status, null);
        }
        public Filter {
            Objects.requireNonNull(scope);
            scriptId = scriptId == null ? "" : scriptId;
            if (scope != Scope.SCRIPT && !scriptId.isEmpty()) throw new IllegalArgumentException("Unexpected script ID");
            keyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        }

        private boolean matches(Entry entry) {
            return entry.scope() == scope && (scriptId.isEmpty() || scriptId.equals(entry.scriptId))
                    && (status == null || status == entry.requestStatus())
                    && (resourceType == null || resourceType.isEmpty() || resourceType.equalsIgnoreCase(entry.resourceType()))
                    && ModuleLog.matches(entry, source, level, kind, keyword);
        }
    }

    /** The stored values are part of the existing log format, independent of UI locale. */
    public enum RequestStatus {
        PENDING("处理中"), INTERRUPTED("已中断"), ALLOWED("已放行"), BLOCKED("已拦截"),
        REWRITTEN("已改写"), SUBSTITUTED("已替代"), FAILED("处理失败"), UNKNOWN("未确认"), OTHER("");

        private final String stored;
        RequestStatus(String stored) { this.stored = stored; }
        private static final RequestStatus[] ALL = values();
        static RequestStatus decode(String stored) {
            for (RequestStatus status : ALL) if (status.stored.equals(stored)) return status;
            return OTHER;
        }
    }

    public record Entry(long id, long order, long time, Level level, Kind kind, Source source,
                        String title, String status, String context, String targetUrl, String rule,
                        String details, long count, String scriptId) {
        public Entry(long id, long order, long time, Level level, Kind kind, Source source,
                     String title, String status, String context, String targetUrl, String rule, String details, long count) {
            this(id, order, time, level, kind, source, title, status, context, targetUrl, rule, details, count, "");
        }

        public Scope scope() {
            if (kind == Kind.REQUEST) return Scope.NETWORK;
            return kind == Kind.OUTPUT || !scriptId.isEmpty() ? Scope.SCRIPT : Scope.MODULE;
        }

        public RequestStatus requestStatus() {
            if (kind != Kind.REQUEST) return RequestStatus.OTHER;
            if (source == Source.SCRIPT && status.startsWith("HTTP "))
                return level == Level.ERROR || level == Level.WARN ? RequestStatus.FAILED : RequestStatus.ALLOWED;
            return RequestStatus.decode(status);
        }

        public String resourceType() {
            if (kind != Kind.REQUEST) return "";
            if (source == Source.SCRIPT) return "XHR";
            int separator = context.indexOf(" · ");
            return separator < 0 ? context : context.substring(0, separator);
        }

        public String scriptText() {
            if (kind != Kind.OUTPUT) return "";
            if (targetUrl.isEmpty()) return details;
            String prefix = "页面　" + targetUrl + "\n\n";
            return details.startsWith(prefix) ? details.substring(prefix.length()) : details;
        }

        public String displayDetails(android.content.res.Resources strings) {
            if (kind == Kind.OUTPUT) return details;
            return DiagnosticMessages.display(strings, details);
        }

        public Entry {
            scriptId = scriptId == null ? "" : scriptId;
            level = level == null ? Level.INFO : level;
            kind = kind == null ? Kind.EVENT : kind;
            source = source == null ? Source.MODULE : source;
            title = clip(title == null ? "" : title, 512);
            status = clip(status == null ? "" : status, 256);
            context = clip(context == null ? "" : context, 1024);
            targetUrl = clip(targetUrl == null ? "" : targetUrl, 1024);
            rule = clip(rule == null ? "" : rule, 512);
            details = clip(details == null ? "" : details, 16 * 1024);
        }
    }

    public record Counts(int total, int errors, int warnings, int outputs, int requests) {}
    public record Saved(Kind kind, String subject, Entry entry) {}
    public record History(boolean recording, boolean diagnostic, boolean retainScripts, List<Saved> rows) {
        public History(boolean recording, List<Saved> rows) { this(recording, false, false, rows); }
    }

    public interface Store extends AutoCloseable {
        History read();
        void write(History history);
        @Override void close();
    }

    private record EventKey(long occurrence, Source source, String subject, String title, String fingerprint) {}

    private final LinkedHashMap<EventKey, Entry> events = new LinkedHashMap<>();
    private final DiagnosticTimeline timeline = new DiagnosticTimeline();
    private final LinkedHashMap<Long, Entry> requests = new LinkedHashMap<>();
    // Script output must not evict module errors or request diagnostics.
    private final LinkedHashMap<Long, Entry> scriptEntries = new LinkedHashMap<>();
    // Preserve previously retained entries when the script switch is turned off.
    private final Set<Long> retainedScriptRows = new HashSet<>();
    private final Set<Scope> editedSettings = EnumSet.noneOf(Scope.class);
    private final Set<Scope> clearedScopes = EnumSet.noneOf(Scope.class);
    private final Set<String> clearedScriptIds = new HashSet<>();
    private final Set<Runnable> listeners = new HashSet<>();
    private long revision;
    private boolean recording;
    private boolean diagnostic, retainScripts, loaded, queued, closing;
    private long requestGeneration;
    private long storageRevision, persistedRevision = -1;
    private Store store;
    private ScheduledThreadPoolExecutor writer;
    private ScheduledFuture<?> pendingTask;
    private Consumer<RuntimeException> persistenceFailure;
    private String storageProblem = "";

    public synchronized void attach(Store target, Consumer<RuntimeException> onFailure) {
        if (store != null || closing) throw new IllegalStateException("Log store already attached or closed");
        store = target; persistenceFailure = onFailure;
        // Deliberately outside ReloadWorkers: drain producers first, then close this last writer.
        writer = new ScheduledThreadPoolExecutor(1, task -> new Thread(task, "Module-log"));
        writer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        writer.setRemoveOnCancelPolicy(true);
        schedule(0);
    }

    public synchronized String storageProblem() { return storageProblem; }

    private void schedule(long delay) {
        if (writer == null || closing || queued) return;
        queued = true;
        pendingTask = writer.schedule(() -> {
            boolean failed = false;
            try { persist(); }
            catch (RuntimeException error) { failed = true; persistenceFailed(error); }
            finally {
                synchronized (this) {
                    queued = false;
                    if (failed || persistedRevision != storageRevision) schedule(failed ? 5000 : 250);
                }
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void persist() {
        if (!loaded) {
            History previous = store.read();
            synchronized (this) { restore(previous); loaded = true; }
        }
        History snapshot;
        long saving;
        synchronized (this) { snapshot = history(); saving = storageRevision; }
        store.write(snapshot);
        synchronized (this) { persistedRevision = saving; storageProblem(""); }
    }

    private void persistenceFailed(RuntimeException error) {
        synchronized (this) { storageProblem("日志存储失败 · 新记录暂存内存，稍后重试"); }
        if (persistenceFailure != null) persistenceFailure.accept(error);
    }

    private void storageProblem(String value) {
        if (!storageProblem.equals(value)) { storageProblem = value; changed(); }
    }

    public synchronized History history() {
        List<Saved> rows = new ArrayList<>(events.size() + retainedScriptRows.size());
        events.forEach((key, entry) -> rows.add(new Saved(entry.kind, key.subject, entry)));
        // Only legacy network rows restored with negative IDs remain on disk.
        for (Entry entry : requests.values()) {
            if (entry.id >= 0) break;
            rows.add(new Saved(Kind.REQUEST, "", entry));
        }
        for (Entry entry : scriptEntries.values()) {
            if (retainedScriptRows.contains(entry.id)) rows.add(new Saved(entry.kind, entry.scriptId, entry));
        }
        rows.sort(Comparator.comparingLong(row -> row.entry.order));
        return new History(recording, diagnostic, retainScripts, List.copyOf(rows));
    }

    public synchronized void restore(History previous) {
        if (!editedSettings.contains(Scope.NETWORK)) recording = previous.recording;
        if (!editedSettings.contains(Scope.MODULE)) diagnostic = previous.diagnostic;
        if (!editedSettings.contains(Scope.SCRIPT)) {
            retainScripts = previous.retainScripts;
            if (retainScripts) retainedScriptRows.addAll(scriptEntries.keySet());
        }
        if (clearedScopes.size() < Scope.values().length) {
            long cutoff = System.currentTimeMillis() - MAX_AGE_MS;
            var liveEvents = new LinkedHashMap<>(events);
            var liveRequests = new LinkedHashMap<>(requests);
            var liveOutputs = new LinkedHashMap<>(scriptEntries);
            events.clear(); requests.clear(); scriptEntries.clear();
            long order = -previous.rows.size();
            for (Saved saved : previous.rows) {
                Entry old = saved.entry;
                if (old.time > 0 && old.time < cutoff) continue;
                if (clearedScopes.contains(old.scope()) || clearedScriptIds.contains(old.scriptId)) continue;
                String status = old.requestStatus() == RequestStatus.PENDING ? RequestStatus.INTERRUPTED.stored : old.status;
                Entry entry = new Entry(order, order, old.time, old.level, saved.kind, old.source,
                        old.title, status, old.context, old.targetUrl, old.rule, old.details, old.count, old.scriptId);
                switch (entry.scope()) {
                    case MODULE -> events.put(new EventKey(
                            saved.kind == Kind.ERROR ? 0 : (saved.subject.isEmpty() ? order : -1),
                            old.source, saved.subject, old.title,
                            saved.subject.isEmpty() ? "" : fingerprint(old.details)), entry);
                    case NETWORK -> requests.put(order, entry);
                    case SCRIPT -> {
                        scriptEntries.put(order, entry);
                        retainedScriptRows.add(order);
                    }
                }
                order++;
            }
            liveEvents.forEach((key, entry) -> {
                Entry old = events.remove(key);
                if (old != null) entry = new Entry(entry.id, entry.order, entry.time, entry.level, entry.kind,
                        entry.source, entry.title, entry.status, entry.context, entry.targetUrl, entry.rule,
                        entry.details, old.count + entry.count);
                events.put(key, entry);
            });
            requests.putAll(liveRequests); scriptEntries.putAll(liveOutputs);
            trimEvents(); trim(requests, LIMIT_REQUESTS); trimOutputs();
        }
        clearedScopes.clear();
        clearedScriptIds.clear();
        changed();
    }

    /** Off the UI thread, after every log producer has stopped; flush before a new generation loads. */
    @Override public void close() {
        ScheduledThreadPoolExecutor current;
        synchronized (this) {
            current = writer;
            if (current == null) { closing = true; return; }
            if (!closing) {
                closing = true;
                if (pendingTask != null) { pendingTask.cancel(false); pendingTask = null; }
                current.setExecuteExistingDelayedTasksAfterShutdownPolicy(true);
                current.execute(() -> {
                    try { persist(); }
                    catch (RuntimeException error) { persistenceFailed(error); }
                    finally { store.close(); }
                });
                current.shutdown();
            }
        }
        boolean interrupted = false;
        try {
            for (;;) {
                try { if (current.awaitTermination(1, TimeUnit.SECONDS)) return; }
                catch (InterruptedException ignored) { interrupted = true; }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }

    public synchronized void observe(Runnable listener) { listeners.add(listener); }
    public synchronized void removeObserver(Runnable listener) { listeners.remove(listener); }
    public synchronized boolean recording() { return recording; }
    public void recording(boolean value) { enabled(Scope.NETWORK, value); }

    public synchronized boolean enabled(Scope scope) {
        return switch (scope) {
            case MODULE -> diagnostic;
            case NETWORK -> recording;
            case SCRIPT -> retainScripts;
        };
    }

    public synchronized void enabled(Scope scope, boolean value) {
        editedSettings.add(scope);
        if (enabled(scope) == value) return;
        switch (scope) {
            case MODULE -> diagnostic = value;
            case NETWORK -> recording = value;
            case SCRIPT -> retainScripts = value;
        }
        changed();
    }

    public synchronized void event(Source source, String title, String details) {
        event(source, title, "", details);
    }

    public synchronized void event(Source source, String title, String status, String details) {
        addEvent(new EventKey(revision + 1, source, "", clip(title, 512), ""),
                Level.INFO, Kind.EVENT, 1, status, "", "", details);
    }

    public synchronized void warn(Source source, String title, String status, String details) {
        addEvent(new EventKey(revision + 1, source, "", clip(title, 512), ""),
                Level.WARN, Kind.EVENT, 1, status, "", "", details);
    }

    public synchronized void foldedWarn(Source source, String subject, String title, String status, String details) {
        String keySubject = subject == null || subject.isEmpty() ? title : subject;
        addEvent(new EventKey(-1, source, clip(keySubject, 1024), clip(title, 512), fingerprint(details)),
                Level.WARN, Kind.EVENT, 1, status, "", "", details);
    }

    public synchronized void foldedInfo(Source source, String subject, String title, String status, String details) {
        String keySubject = subject == null || subject.isEmpty() ? title : subject;
        addEvent(new EventKey(-1, source, clip(keySubject, 1024), clip(title, 512), fingerprint(details)),
                Level.INFO, Kind.EVENT, 1, status, "", "", details);
    }

    public synchronized void nativeEvent(Level level, String title, String status, String details) {
        if (level == Level.DEBUG && !diagnostic) return;
        Kind kind = level == Level.ERROR ? Kind.ERROR : Kind.EVENT;
        long occ = level == Level.ERROR ? 0 : -1;
        addEvent(new EventKey(occ, Source.NATIVE, "native", clip(title, 512), fingerprint(details)),
                level, kind, 1, status, "", "", details);
    }

    public synchronized void diagnostic(Source source, String title, String status, String details) {
        if (!diagnostic) return;
        addEvent(new EventKey(revision + 1, source, "", clip(title, 512), ""),
                Level.DEBUG, Kind.EVENT, 1, status, "", "", details);
    }

    public synchronized long nextTrace() { return timeline.next(); }

    /** Fixed event codes and non-personal machine fields only. Never supply URLs or message text. */
    public synchronized void mark(int tab, String code, String fields) {
        timeline.mark(System.nanoTime(), tab, code, fields);
    }

    public synchronized void trace(Source source, Level level, String code, long trace, int tab,
                                   String title, String status, String fields) {
        if (level == Level.DEBUG && !diagnostic) return;
        long id = trace > 0 ? trace : timeline.next();
        Kind kind = level == Level.ERROR ? Kind.ERROR : Kind.EVENT;
        String subject = DiagnosticTimeline.code(code) + ":" + id + ":" + tab;
        EventKey key = new EventKey(level == Level.DEBUG ? revision + 1 : kind == Kind.ERROR ? 0 : -1,
                source, level == Level.DEBUG ? "" : subject, title, level.name());
        recordEvent(key, level, kind, 1, status, "", "", "", code, id, tab, fields);
    }

    public String diagnosticReport(boolean network, boolean scripts) {
        String settings;
        List<Entry> moduleRows, networkRows, scriptRows;
        synchronized (this) {
            settings = timeline.status() + " detailed=" + diagnostic + " networkRecording=" + recording
                    + " retainScripts=" + retainScripts + " historyLoaded=" + loaded + " storageError=" + !storageProblem.isEmpty();
            moduleRows = List.copyOf(events.values());
            networkRows = network ? List.copyOf(requests.values()) : null;
            scriptRows = scripts ? List.copyOf(scriptEntries.values()) : null;
        }
        return DiagnosticTimeline.report(settings, moduleRows, networkRows, scriptRows);
    }

    public synchronized void error(Source source, String subject, String title, String category, long count) {
        addEvent(new EventKey(0, source, clip(subject, 1024), clip(title, 512), fingerprint(category)),
                Level.ERROR, Kind.ERROR, count, "异常", "", "", category);
    }

    /** Capture the recording state at dispatch so a clear cannot resurrect an old GM request. */
    public synchronized long networkTicket() { return recording ? requestGeneration + 1 : 0; }

    public synchronized void networkResult(String title, int status, String details) {
        networkResult(networkTicket(), title, status, "", details);
    }

    public synchronized void networkResult(long ticket, String title, int status, String address, String details) {
        if (ticket == 0 || ticket != requestGeneration + 1) return;
        long id = revision + 1;
        Level level = status >= 500 || status <= 0 ? Level.ERROR : status >= 400 ? Level.WARN : Level.INFO;
        requests.put(id, new Entry(id, id, System.currentTimeMillis(), level, Kind.REQUEST, Source.SCRIPT,
                title, status <= 0 ? RequestStatus.FAILED.stored : "HTTP " + status, "GM 请求",
                safeOrigin(address), "", details, 1));
        boolean evictsStoredRow = requests.size() > LIMIT_REQUESTS && requests.keySet().iterator().next() < 0;
        trim(requests, LIMIT_REQUESTS);
        changed(evictsStoredRow);
    }

    public void scriptOutput(String name, String address, String text) {
        scriptOutput("", name, address, text);
    }

    public synchronized void scriptOutput(String scriptId, String name, String address, String text) {
        addScriptOutput(scriptId, name, address, clip(text, 8192), "输出", Level.INFO);
    }

    public void scriptOutputDropped(String name, String address, long count) {
        scriptOutputDropped("", name, address, count);
    }

    public synchronized void scriptOutputDropped(String scriptId, String name, String address, long count) {
        if (count > 0) addScriptOutput(scriptId, name, address, "日志过多，已省略 " + count + " 条输出。", "省略", Level.WARN);
    }

    private void addScriptOutput(String scriptId, String name, String address, String text, String status, Level level) {
        long id = revision + 1;
        String page = safeOrigin(address);
        addScriptEntry(new Entry(id, id, System.currentTimeMillis(), level, Kind.OUTPUT, Source.SCRIPT,
                scriptName(name), status, "GM_log", page, "",
                (page.isEmpty() ? "" : "页面　" + page + "\n\n") + text, 1, scriptId));
    }

    public synchronized void scriptError(String scriptId, String name, String category, long count) {
        if (scriptId == null || scriptId.isEmpty() || count <= 0) return;
        long id = revision + 1;
        String title = scriptName(name);
        for (Entry old : scriptEntries.values()) {
            if (old.kind == Kind.ERROR && old.scriptId.equals(scriptId) && old.title.equals(title)
                    && old.details.equals(category) && retainedScriptRows.contains(old.id) == retainScripts) {
                id = old.id;
                count += old.count;
                break;
            }
        }
        addScriptEntry(new Entry(id, revision + 1, System.currentTimeMillis(), Level.ERROR, Kind.ERROR, Source.SCRIPT,
                title, "异常", "", "", "", category, count, scriptId));
    }

    private void addScriptEntry(Entry entry) {
        scriptEntries.remove(entry.id);
        scriptEntries.put(entry.id, entry);
        if (retainScripts) retainedScriptRows.add(entry.id);
        boolean evictsStoredRow = trimOutputs();
        changed(retainScripts || evictsStoredRow);
    }

    private boolean trimOutputs() {
        int retained = retainedScriptRows.size();
        int scriptOutputChars = 0;
        for (Entry entry : scriptEntries.values()) scriptOutputChars += entry.title.length() + entry.details.length();
        while (scriptEntries.size() > LIMIT_OUTPUTS || scriptOutputChars > LIMIT_OUTPUT_CHARS) {
            Entry removed = scriptEntries.remove(scriptEntries.keySet().iterator().next());
            retainedScriptRows.remove(removed.id);
            scriptOutputChars -= removed.title.length() + removed.details.length();
        }
        return retained != retainedScriptRows.size();
    }

    public void failure(Source source, String subject, String stage, String safeLabel, Throwable failure) {
        while ((failure instanceof java.util.concurrent.ExecutionException
                || failure instanceof java.util.concurrent.CompletionException) && failure.getCause() != null)
            failure = failure.getCause();
        String detail = failureDetails(failure);
        error(source, subject, stage, safeLabel.isEmpty() ? detail : safeLabel + "\n" + detail, 1);
    }

    public void warnFailure(Source source, String subject, String stage, String safeLabel, Throwable failure) {
        while ((failure instanceof java.util.concurrent.ExecutionException
                || failure instanceof java.util.concurrent.CompletionException) && failure.getCause() != null)
            failure = failure.getCause();
        String detail = failureDetails(failure);
        foldedWarn(source, subject, stage, "降级", safeLabel.isEmpty() ? detail : safeLabel + "\n" + detail);
    }

    // Never copy arbitrary exception messages: network errors can contain signed URLs or cookies.
    public static String failureDetails(Throwable failure) {
        StringBuilder detail = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        String location = "";
        for (int depth = 0; failure != null && depth < 4 && seen.add(failure); depth++, failure = failure.getCause()) {
            if (depth > 0) detail.append(" → ");
            detail.append(failure.getClass().getSimpleName());
            String reason = failure instanceof HttpStatusCarrier http ? "HTTP " + http.httpStatus()
                    : failure instanceof java.net.UnknownHostException ? "域名解析失败"
                    : failure instanceof java.net.SocketTimeoutException ? "连接或传输超时"
                    : failure instanceof java.net.ConnectException ? "无法连接服务器"
                    : failure instanceof javax.net.ssl.SSLException ? "TLS 连接或证书校验失败"
                    : failure instanceof java.io.FileNotFoundException ? "文件不存在或没有访问权限"
                    : failure instanceof SecurityException ? "系统拒绝访问权限" : "";
            if (!reason.isEmpty()) detail.append("（").append(reason).append('）');
            if (location.isEmpty()) for (StackTraceElement frame : failure.getStackTrace()) {
                if (frame.getClassName().startsWith("io.github.chromix.")) {
                    location = frame.getClassName().substring("io.github.chromix.".length())
                            + "." + frame.getMethodName() + ":" + frame.getLineNumber();
                    break;
                }
            }
        }
        if (!location.isEmpty()) detail.append("\n位置　").append(location);
        return detail.toString();
    }

    public void remoteFailure(Source source, String stage, String address, Throwable failure) {
        String label = safeOrigin(address);
        failure(source, label, stage, label, failure);
    }

    public static String scriptName(String name) {
        String label = name.length() > 120 ? name.substring(0, 120) + "…" : name;
        return label.replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", " ");
    }

    private static String fingerprint(String text) {
        if (text == null || text.isEmpty()) return "";
        int h1 = 0x811c9dc5;
        int h2 = 0x01000193;
        int limit = Math.min(text.length(), 4096);
        for (int i = 0; i < limit; i++) {
            char c = text.charAt(i);
            h1 = (h1 ^ c) * 0x01000193;
            h2 = ((h2 << 5) + h2) ^ c;
        }
        return Integer.toHexString(h1) + ":" + Integer.toHexString(h2) + ":" + text.length();
    }

    private void addEvent(EventKey key, Level level, Kind kind, long count, String status,
                          String targetUrl, String rule, String details) {
        String code = switch (key.subject) {
            case "download_apps", "download_home", "external_download", "system_download" ->
                    key.subject.toUpperCase(Locale.ROOT);
            default -> key.source == Source.MODULE && key.subject.matches("[A-Z][A-Z0-9_]{2,47}")
                    ? key.subject : key.source.name() + "-" + level.name();
        };
        recordEvent(key, level, kind, count, status, targetUrl, rule, details, code, 0, -1,
                level == Level.ERROR || level == Level.WARN ? DiagnosticTimeline.exception(details) : "");
    }

    private void recordEvent(EventKey key, Level level, Kind kind, long count, String status, String targetUrl,
                             String rule, String details, String code, long trace, int tab, String fields) {
        Entry previous = events.remove(key);
        long order = revision + 1;
        long now = System.currentTimeMillis();
        String context = timeline.context(System.nanoTime(), code, trace == 0 ? timeline.next() : trace, tab,
                DiagnosticTimeline.first(previous, now),
                fields, level == Level.ERROR || level == Level.WARN);
        events.put(key, new Entry(previous == null ? order : previous.id, order, now,
                level, kind, key.source, key.title, status, context, targetUrl, rule, details,
                (previous == null ? 0 : previous.count) + count));
        trimEvents();
        changed();
    }

    private void trimEvents() {
        while (events.size() > LIMIT_EVENTS) {
            EventKey oldest = events.keySet().iterator().next();
            for (var row : events.entrySet()) {
                if (row.getValue().level == Level.DEBUG) { oldest = row.getKey(); break; }
            }
            events.remove(oldest);
            timeline.evicted();
        }
    }

    public synchronized long begin(int tab, String address, String origin, String page, String type) {
        if (!recording) return 0;
        URI uri = webAddress(address);
        String url = safeOrigin(address, uri);
        String frame = safeOrigin(origin), top = safeOrigin(page);
        String details = "请求地址　" + url;
        if (!top.isEmpty() && !top.equals(url)) details += "\n所在页面　" + top;
        if (!frame.isEmpty() && !frame.equals(top) && !frame.equals(url)) details += "\n发起页面　" + frame;
        String host = uri == null ? null : uri.getHost();
        long id = revision + 1;
        requests.put(id, new Entry(id, id, System.currentTimeMillis(), Level.DEBUG, Kind.REQUEST, Source.ADBLOCK,
                host == null ? "网络请求" : host, RequestStatus.PENDING.stored, type + " · 标签页 " + tab, url, "", details, 1));
        boolean evictsStoredRow = requests.size() > LIMIT_REQUESTS && requests.keySet().iterator().next() < 0;
        trim(requests, LIMIT_REQUESTS);
        changed(evictsStoredRow);
        return id;
    }

    public synchronized void complete(long id, String status, String safeDetails) {
        complete(id, status, "", safeDetails, Level.INFO);
    }

    public void complete(long id, RequestStatus status, String rule, String safeDetails, Level level) {
        complete(id, status.stored, rule, safeDetails, level);
    }

    public synchronized void complete(long id, String status, String rule, String safeDetails, Level level) {
        Entry previous = requests.get(id);
        if (previous == null || previous.requestStatus() != RequestStatus.PENDING) return;
        requests.remove(id);
        requests.put(id, new Entry(id, revision + 1, System.currentTimeMillis(), level, Kind.REQUEST,
                Source.ADBLOCK, previous.title, status, previous.context, previous.targetUrl,
                rule == null ? "" : rule,
                previous.details + (safeDetails.isEmpty() ? "" : "\n" + safeDetails), 1));
        changed(false);
    }

    private static void trim(Map<?, ?> rows, int limit) {
        while (rows.size() > limit) rows.remove(rows.keySet().iterator().next());
    }

    private void changed() { changed(true); }

    private void changed(boolean persist) {
        revision++;
        if (persist) {
            storageRevision++;
            schedule(250);
        }
        if (listeners.isEmpty() || refreshQueued) return;
        refreshQueued = true;
        java.util.concurrent.ForkJoinPool.commonPool().execute(this::notifyChanges);
    }

    private boolean refreshQueued;
    private void notifyChanges() {
        while (true) {
            List<Runnable> snapshot;
            long notifying;
            synchronized (this) {
                snapshot = new ArrayList<>(listeners);
                notifying = revision;
            }
            for (Runnable listener : snapshot) {
                try { listener.run(); } catch (RuntimeException ignored) { /* detached view */ }
            }
            synchronized (this) {
                if (notifying != revision && !listeners.isEmpty()) continue;
                refreshQueued = false;
                return;
            }
        }
    }

    public synchronized void clear() {
        for (Scope scope : Scope.values()) clearScope(scope, "");
        changed();
    }

    public synchronized void clearRequests() {
        clearScope(Scope.NETWORK, "");
        changed();
    }

    /** The caller confirms the entire page or the script, irrespective of search and chip filters. */
    public synchronized void clear(Filter filter) {
        clearScope(filter.scope, filter.scriptId);
        changed();
    }

    private void clearScope(Scope scope, String scriptId) {
        if (!loaded) {
            if (scriptId.isEmpty()) clearedScopes.add(scope);
            else clearedScriptIds.add(scriptId);
        }
        switch (scope) {
            case MODULE -> { events.clear(); timeline.clear(); }
            case NETWORK -> { requestGeneration++; requests.clear(); }
            case SCRIPT -> {
                scriptEntries.values().removeIf(e -> scriptId.isEmpty() || e.scriptId.equals(scriptId));
                retainedScriptRows.retainAll(scriptEntries.keySet());
                trimOutputs();
            }
        }
    }

    public synchronized long revision() { return revision; }
    public synchronized boolean isEmpty() { return events.isEmpty() && requests.isEmpty() && scriptEntries.isEmpty(); }
    public synchronized boolean hasRequests() { return !requests.isEmpty(); }

    public synchronized Counts counts() {
        return counts(null);
    }

    public synchronized Counts counts(Source filter) {
        int total = 0, errors = 0, warnings = 0, outputs = 0, reqs = 0;
        for (Entry e : events.values()) {
            if (filter != null && e.source != filter) continue;
            total++;
            if (e.level == Level.ERROR) errors++;
            else if (e.level == Level.WARN) warnings++;
        }
        for (Entry e : scriptEntries.values()) {
            if (filter != null && e.source != filter) continue;
            total++;
            if (e.kind == Kind.OUTPUT) outputs++;
            if (e.level == Level.ERROR) errors++;
            else if (e.level == Level.WARN) warnings++;
        }
        for (Entry e : requests.values()) {
            if (filter != null && e.source != filter) continue;
            total++;
            reqs++;
            if (e.level == Level.ERROR) errors++;
            else if (e.level == Level.WARN) warnings++;
        }
        return new Counts(total, errors, warnings, outputs, reqs);
    }

    public synchronized List<Entry> recent(Source filter) {
        return query(filter, null, null, "", 0, Integer.MAX_VALUE);
    }

    public synchronized List<Entry> query(Source source, Level level, Kind kind, String keyword, int offset, int limit) {
        List<Entry> rows = new ArrayList<>();
        for (Scope scope : Scope.values())
            collect(new Filter(scope, "", source, level, kind, keyword), rows);
        return page(rows, offset, limit);
    }

    public synchronized List<Entry> query(Filter filter, int offset, int limit) {
        List<Entry> rows = new ArrayList<>();
        collect(filter, rows);
        return page(rows, offset, limit);
    }

    public synchronized int count(Filter filter) { return collect(filter, null); }

    private int collect(Filter filter, List<Entry> rows) {
        Collection<Entry> entries = switch (filter.scope) {
            case MODULE -> events.values();
            case NETWORK -> requests.values();
            case SCRIPT -> scriptEntries.values();
        };
        int count = 0;
        for (Entry entry : entries) {
            if (filter.matches(entry)) {
                if (rows != null) rows.add(entry);
                count++;
            }
        }
        return count;
    }

    private static List<Entry> page(List<Entry> rows, int offset, int limit) {
        offset = Math.max(0, offset);
        if (offset >= rows.size() || limit <= 0) return Collections.emptyList();
        rows.sort(Comparator.comparingLong(Entry::order).reversed());
        if (offset == 0 && rows.size() <= limit) return rows;
        return new ArrayList<>(rows.subList(offset, offset + Math.min(rows.size() - offset, limit)));
    }

    private static boolean matches(Entry entry, Source source, Level level, Kind kind, String q) {
        if (source != null && entry.source != source) return false;
        if (level != null && entry.level != level) return false;
        if (kind != null && entry.kind != kind) return false;
        if (q.isEmpty()) return true;
        return entry.title.toLowerCase(Locale.ROOT).contains(q)
                || entry.status.toLowerCase(Locale.ROOT).contains(q)
                || entry.context.toLowerCase(Locale.ROOT).contains(q)
                || entry.targetUrl.toLowerCase(Locale.ROOT).contains(q)
                || entry.rule.toLowerCase(Locale.ROOT).contains(q)
                || entry.details.toLowerCase(Locale.ROOT).contains(q);
    }

    public String exportLog(String environmentHeader) { return exportLog(environmentHeader, null); }

    public String exportLog(String environmentHeader, android.content.res.Resources strings) {
        return exportLog(environmentHeader, strings, null);
    }

    public String exportLog(String environmentHeader, android.content.res.Resources strings, Filter filter) {
        // Snapshot immutable entries under the lock. Formatting must not block CDP producers.
        List<Entry> all;
        boolean active;
        synchronized (this) {
            all = filter == null ? recent(null) : query(filter, 0, Integer.MAX_VALUE);
            active = filter == null ? recording : enabled(filter.scope);
        }
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);
        int errors = 0, warnings = 0, outputs = 0, reqs = 0;
        for (Entry entry : all) {
            if (entry.level == Level.ERROR) errors++;
            if (entry.level == Level.WARN) warnings++;
            if (entry.kind == Kind.OUTPUT) outputs++;
            if (entry.kind == Kind.REQUEST) reqs++;
        }
        Counts c = new Counts(all.size(), errors, warnings, outputs, reqs);
        StringBuilder out = new StringBuilder();
        out.append("# chromix Diagnostic Log\n");
        out.append("# Exported: ").append(fmt.format(new Date())).append('\n');
        if (filter != null) out.append("# Scope: ").append(filter.scope).append('\n');
        if ((filter == null || filter.scope == Scope.MODULE) && environmentHeader != null && !environmentHeader.isEmpty()) {
            for (String line : environmentHeader.split("\\R")) {
                if (!line.isEmpty()) out.append("# ").append(line).append('\n');
            }
        }
        out.append("# Summary: total=").append(c.total)
                .append(" errors=").append(c.errors)
                .append(" warnings=").append(c.warnings)
                .append(" script_outputs=").append(c.outputs)
                .append(" requests=").append(c.requests)
                .append(" recording=").append(active).append('\n');
        out.append("========================================================================\n");
        for (Entry e : all) {
            out.append('[').append(fmt.format(new Date(e.time))).append("] ")
                    .append('[').append(e.level.name()).append("] ")
                    .append('[').append(DiagnosticMessages.display(strings, e.source.label)).append("] ")
                    .append(e.scope() == Scope.MODULE || e.source == Source.ADBLOCK || e.source == Source.NATIVE || e.source == Source.MODULE
                            ? DiagnosticMessages.display(strings, e.title) : e.title);
            if (!e.status.isEmpty()) out.append(" (").append(DiagnosticMessages.display(strings, e.status));
            if (e.count > 1) out.append(e.status.isEmpty() ? " (×" + e.count + ")" : " ×" + e.count + ")");
            else if (!e.status.isEmpty()) out.append(')');
            out.append('\n');
            if (!e.context.isEmpty()) out.append("  context: ").append(e.context).append('\n');
            if (!e.targetUrl.isEmpty()) out.append("  url: ").append(e.targetUrl).append('\n');
            if (!e.rule.isEmpty()) out.append("  rule: ").append(e.rule).append('\n');
            if (!e.details.isEmpty()) {
                for (String line : e.displayDetails(strings).split("\\R")) {
                    out.append("  ").append(line).append('\n');
                }
            }
            out.append('\n');
        }
        return out.toString();
    }

    public static String safeOrigin(String address) { return safeOrigin(address, webAddress(address)); }

    private static String safeOrigin(String address, URI uri) {
        if (uri == null) return address == null || address.isEmpty() ? "" : "（地址已隐藏）";
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
    }

    public static String safeUrl(String address) {
        return safeUrl(address, webAddress(address));
    }

    private static String clip(String value, int limit) {
        if (value.length() <= limit) return value;
        String suffix = "… [truncated]";
        int end = limit - suffix.length();
        if (Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end) + suffix;
    }

    private static URI webAddress(String address) {
        if (address == null) return null;
        try {
            URI uri = new URI(address);
            if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())
                    || "ws".equalsIgnoreCase(uri.getScheme()) || "wss".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getHost().length() <= 255) return uri;
        } catch (java.net.URISyntaxException ignored) {}
        return null;
    }

    private static String safeUrl(String address, URI uri) {
        if (uri == null) return address == null || address.isEmpty() ? "" : "（地址已隐藏）";
        String path = uri.getRawPath();
        if (path == null) path = "";
        if (path.length() > 1024) path = "/…";
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort()) + path;
    }
}
