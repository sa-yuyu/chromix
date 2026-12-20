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
                        String details, long count) {
        public RequestStatus requestStatus() {
            return kind == Kind.REQUEST ? RequestStatus.decode(status) : RequestStatus.OTHER;
        }

        public String displayDetails(android.content.res.Resources strings) {
            if (kind == Kind.OUTPUT) return details;
            return DiagnosticMessages.display(strings, details);
        }

        public Entry {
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
    public record History(boolean recording, List<Saved> rows) {}

    public interface Store extends AutoCloseable {
        History read();
        void write(History history);
        @Override void close();
    }

    private record EventKey(long occurrence, Source source, String subject, String title, String fingerprint) {}

    private final LinkedHashMap<EventKey, Entry> events = new LinkedHashMap<>();
    private final LinkedHashMap<Long, Entry> requests = new LinkedHashMap<>();
    // Script output must not evict module errors or request diagnostics.
    private final LinkedHashMap<Long, Entry> scriptOutputs = new LinkedHashMap<>();
    private int scriptOutputChars;
    private final Set<Runnable> listeners = new HashSet<>();
    private long revision;
    private boolean recording;
    private boolean recordingEdited, clearedBeforeLoad, loaded, queued, closing;
    private long persistedRevision = -1;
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
                    if (failed || persistedRevision != revision) schedule(failed ? 5000 : 250);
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
        synchronized (this) { snapshot = history(); saving = revision; }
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
        List<Saved> rows = new ArrayList<>(events.size() + requests.size() + scriptOutputs.size());
        events.forEach((key, entry) -> rows.add(new Saved(entry.kind, key.subject, entry)));
        requests.values().forEach(entry -> rows.add(new Saved(Kind.REQUEST, "", entry)));
        scriptOutputs.values().forEach(entry -> rows.add(new Saved(Kind.OUTPUT, "", entry)));
        rows.sort(Comparator.comparingLong(row -> row.entry.order));
        return new History(recording, List.copyOf(rows));
    }

    public synchronized void restore(History previous) {
        if (!recordingEdited) recording = previous.recording;
        if (!clearedBeforeLoad) {
            long cutoff = System.currentTimeMillis() - MAX_AGE_MS;
            var liveEvents = new LinkedHashMap<>(events);
            var liveRequests = new LinkedHashMap<>(requests);
            var liveOutputs = new LinkedHashMap<>(scriptOutputs);
            events.clear(); requests.clear(); scriptOutputs.clear();
            long order = -previous.rows.size();
            for (Saved saved : previous.rows) {
                Entry old = saved.entry;
                if (old.time > 0 && old.time < cutoff) continue;
                String status = old.requestStatus() == RequestStatus.PENDING ? RequestStatus.INTERRUPTED.stored : old.status;
                Entry entry = new Entry(order, order, old.time, old.level, saved.kind, old.source,
                        old.title, status, old.context, old.targetUrl, old.rule, old.details, old.count);
                switch (saved.kind) {
                    case EVENT, ERROR -> events.put(new EventKey(
                            saved.kind == Kind.ERROR ? 0 : (saved.subject.isEmpty() ? order : -1),
                            old.source, saved.subject, old.title,
                            saved.subject.isEmpty() ? "" : fingerprint(old.details)), entry);
                    case REQUEST -> requests.put(order, entry);
                    case OUTPUT -> scriptOutputs.put(order, entry);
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
            requests.putAll(liveRequests); scriptOutputs.putAll(liveOutputs);
            trim(events, LIMIT_EVENTS); trim(requests, LIMIT_REQUESTS); trimOutputs();
        }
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
    public synchronized void recording(boolean value) {
        recordingEdited = true;
        if (recording != value) { recording = value; changed(); }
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
        Kind kind = level == Level.ERROR ? Kind.ERROR : Kind.EVENT;
        long occ = level == Level.ERROR ? 0 : -1;
        addEvent(new EventKey(occ, Source.NATIVE, "native", clip(title, 512), fingerprint(details)),
                level, kind, 1, status, "", "", details);
    }

    public synchronized void diagnostic(Source source, String title, String status, String details) {
        if (!recording) return;
        addEvent(new EventKey(revision + 1, source, "", clip(title, 512), ""),
                Level.DEBUG, Kind.EVENT, 1, status, "", "", details);
    }

    public synchronized void error(Source source, String subject, String title, String category, long count) {
        addEvent(new EventKey(0, source, clip(subject, 1024), clip(title, 512), fingerprint(category)),
                Level.ERROR, Kind.ERROR, count, "异常", "", "", category);
    }

    public synchronized void networkResult(String title, int status, String details) {
        if (status >= 400) {
            addEvent(new EventKey(revision + 1, Source.SCRIPT, "", clip(title, 512), ""),
                    status >= 500 ? Level.ERROR : Level.WARN, Kind.EVENT, 1, "HTTP " + status, "", "", details);
            return;
        }
        if (!recording) return;
        long id = revision + 1;
        requests.put(id, new Entry(id, id, System.currentTimeMillis(), Level.INFO, Kind.REQUEST, Source.SCRIPT,
                title, "HTTP " + status, "GM 请求", "", "", details, 1));
        trim(requests, LIMIT_REQUESTS);
        changed();
    }

    public synchronized void scriptOutput(String name, String address, String text) {
        String suffix = "… [truncated]";
        if (text.length() > 8192) text = text.substring(0, 8192 - suffix.length()) + suffix;
        addScriptOutput(name, address, text, "输出", Level.INFO);
    }

    public synchronized void scriptOutputDropped(String name, String address, long count) {
        if (count > 0) addScriptOutput(name, address, "日志过多，已省略 " + count + " 条输出。", "省略", Level.WARN);
    }

    private void addScriptOutput(String name, String address, String text, String status, Level level) {
        long id = revision + 1;
        String page = safeUrl(address);
        Entry entry = new Entry(id, id, System.currentTimeMillis(), level, Kind.OUTPUT, Source.SCRIPT,
                scriptName(name), status, "GM_log", page, "",
                (page.isEmpty() ? "" : "页面　" + page + "\n\n") + text, 1);
        scriptOutputs.put(id, entry);
        trimOutputs();
        changed();
    }

    private void trimOutputs() {
        scriptOutputChars = 0;
        for (Entry entry : scriptOutputs.values()) scriptOutputChars += entry.title.length() + entry.details.length();
        while (scriptOutputs.size() > LIMIT_OUTPUTS || scriptOutputChars > LIMIT_OUTPUT_CHARS) {
            Entry removed = scriptOutputs.remove(scriptOutputs.keySet().iterator().next());
            scriptOutputChars -= removed.title.length() + removed.details.length();
        }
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
        String label = safeUrl(address);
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
        Entry previous = events.remove(key);
        long order = revision + 1;
        events.put(key, new Entry(previous == null ? order : previous.id, order, System.currentTimeMillis(),
                level, kind, key.source, key.title, status, "", targetUrl, rule, details,
                (previous == null ? 0 : previous.count) + count));
        trim(events, LIMIT_EVENTS);
        changed();
    }

    public synchronized long begin(int tab, String address, String origin, String page, String type) {
        if (!recording) return 0;
        URI uri = webAddress(address);
        String url = safeUrl(address, uri);
        String frame = safeUrl(origin), top = safeUrl(page);
        String details = "请求地址　" + url;
        if (!top.isEmpty() && !top.equals(url)) details += "\n所在页面　" + top;
        if (!frame.isEmpty() && !frame.equals(top) && !frame.equals(url)) details += "\n发起页面　" + frame;
        String host = uri == null ? null : uri.getHost();
        long id = revision + 1;
        requests.put(id, new Entry(id, id, System.currentTimeMillis(), Level.DEBUG, Kind.REQUEST, Source.ADBLOCK,
                host == null ? "网络请求" : host, RequestStatus.PENDING.stored, type + " · 标签页 " + tab, url, "", details, 1));
        trim(requests, LIMIT_REQUESTS);
        changed();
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
        changed();
    }

    private static void trim(Map<?, ?> rows, int limit) {
        while (rows.size() > limit) rows.remove(rows.keySet().iterator().next());
    }

    private void changed() {
        revision++;
        schedule(250);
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
        clearedBeforeLoad = true;
        events.clear(); requests.clear(); scriptOutputs.clear(); scriptOutputChars = 0; changed();
    }

    public synchronized void clearRequests() {
        if (requests.isEmpty()) return;
        requests.clear();
        changed();
    }

    public synchronized long revision() { return revision; }
    public synchronized boolean isEmpty() { return events.isEmpty() && requests.isEmpty() && scriptOutputs.isEmpty(); }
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
        for (Entry e : scriptOutputs.values()) {
            if (filter != null && e.source != filter) continue;
            total++;
            outputs++;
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
        String q = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<Entry> rows = new ArrayList<>();
        if (kind == null || kind == Kind.EVENT || kind == Kind.ERROR) {
            for (Entry entry : events.values()) {
                if (matches(entry, source, level, kind, q)) rows.add(entry);
            }
        }
        if (kind == null || kind == Kind.OUTPUT) {
            for (Entry entry : scriptOutputs.values()) {
                if (matches(entry, source, level, kind, q)) rows.add(entry);
            }
        }
        if (kind == null || kind == Kind.REQUEST) {
            for (Entry entry : requests.values()) {
                if (matches(entry, source, level, kind, q)) rows.add(entry);
            }
        }
        rows.sort(Comparator.comparingLong(Entry::order).reversed());
        if (offset <= 0 && rows.size() <= limit) return rows;
        if (offset >= rows.size()) return Collections.emptyList();
        return new ArrayList<>(rows.subList(offset, Math.min(rows.size(), offset + Math.max(0, limit))));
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

    public synchronized String exportLog(String environmentHeader, android.content.res.Resources strings) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);
        Counts c = counts();
        StringBuilder out = new StringBuilder();
        out.append("# chromix Diagnostic Log\n");
        out.append("# Exported: ").append(fmt.format(new Date())).append('\n');
        if (environmentHeader != null && !environmentHeader.isEmpty()) {
            for (String line : environmentHeader.split("\\R")) {
                if (!line.isEmpty()) out.append("# ").append(line).append('\n');
            }
        }
        out.append("# Summary: total=").append(c.total)
                .append(" errors=").append(c.errors)
                .append(" warnings=").append(c.warnings)
                .append(" script_outputs=").append(c.outputs)
                .append(" requests=").append(c.requests)
                .append(" recording=").append(recording).append('\n');
        out.append("========================================================================\n");
        List<Entry> all = recent(null);
        for (Entry e : all) {
            out.append('[').append(fmt.format(new Date(e.time))).append("] ")
                    .append('[').append(e.level.name()).append("] ")
                    .append('[').append(DiagnosticMessages.display(strings, e.source.label)).append("] ")
                    .append(e.source == Source.ADBLOCK || e.source == Source.NATIVE || e.source == Source.MODULE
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
