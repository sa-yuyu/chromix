// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

import io.github.chromix.core.ModuleLog.Entry;
import io.github.chromix.core.ModuleLog.Level;

/** Owned by ModuleLog. Only machine fields go into the shareable report. */
final class DiagnosticTimeline {
    private record Mark(long at, int tab, String summary) {}
    private final ArrayDeque<Mark> marks = new ArrayDeque<>();
    private static final int CAPACITY = 96;
    private static final long WINDOW_NS = 30_000_000_000L;
    private static final String RUN = Long.toHexString(ThreadLocalRandom.current().nextLong());
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_-]{1,47}");
    private static final Pattern NUMBER = Pattern.compile("-?[0-9]{1,19}");
    private static final Pattern ENDPOINT = Pattern.compile("(?:process|default)_(?:connect|configure|peer|wrong_peer|stream|unknown)_(?:unknown|E[A-Z]{2,16})");
    private static final Set<String> COMMANDS = Set.of(
            "CSS.createStyleSheet", "CSS.enable", "CSS.setStyleSheetText", "DOM.enable",
            "Fetch.continueRequest", "Fetch.continueResponse", "Fetch.disable", "Fetch.enable",
            "Fetch.failRequest", "Fetch.fulfillRequest", "Network.deleteCookies", "Network.enable",
            "Network.getAllCookies", "Network.getCookies", "Network.setCookie", "Page.addScriptToEvaluateOnNewDocument",
            "Page.createIsolatedWorld", "Page.disable", "Page.enable", "Page.getFrameTree", "Page.reload",
            "Page.removeScriptToEvaluateOnNewDocument", "Runtime.addBinding", "Runtime.callFunctionOn",
            "Runtime.disable", "Runtime.enable", "Runtime.evaluate", "Runtime.removeBinding",
            "Runtime.runIfWaitingForDebugger", "Target.detachFromTarget", "Target.getTargetInfo",
            "Target.getTargets", "Target.setAutoAttach");
    private static final Set<String> STAGES = Set.of("CHECK", "REUSE", "LOOKUP", "REGISTER", "CACHE", "LISTS",
            "COMPILE", "COMMIT", "SNAPSHOT", "create", "open", "domains", "frame_tree", "attach", "fetch",
            "running", "connect", "prepare", "register", "templates", "queue", "worker", "document", "transfer",
            "save", "delivery", "timeout", "ack-timeout", "send", "receive", "unknown");
    private static final Set<String> REASONS = Set.of("unknown", "hidden", "hidden_limit", "backoff", "disposed",
            "disabled", "revoked", "picker", "abort", "stopped", "suspended", "ack", "binding_missing",
            "post_rejected", "stale", "engine_unavailable", "queue_full", "document_timeout", "match-timeout",
            "match-failed", "not-ready", "DESTROYED", "DISABLED", "ENGINE_FAILED", "NO_RULES", "SHUTDOWN",
            "context", "unconfirmed", "command_timeout", "write", "target_closed", "renderer_gone", "replaced",
            "detached", "eof", "read", "message", "local_close");
    private static final Pattern FIELD = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}=[A-Za-z0-9_.:$-]{1,100}");
    private static final Pattern HEADER = Pattern.compile("run=[0-9a-f]+ code=[A-Z0-9_-]+ trace=[0-9]+ tab=-?[0-9]+ sinceMs=[0-9]+");
    private static final Pattern EXCEPTION = Pattern.compile("[A-Za-z0-9_$]+(?:Exception|Error)");
    private static final Pattern LOCATION = Pattern.compile("[a-zA-Z0-9_.$<>]+:-?[0-9]+");
    private long serial;
    private int evictions;

    long next() { return ++serial; }
    void evicted() { evictions++; }
    void clear() { marks.clear(); evictions = 0; }

    private void expire(long now) {
        while (!marks.isEmpty() && now - marks.peekFirst().at > WINDOW_NS) marks.removeFirst();
    }

    void mark(long now, int tab, String code, String fields) {
        expire(now);
        if (marks.size() == CAPACITY) marks.removeFirst();
        marks.addLast(new Mark(now, tab, code(code) + fields(fields)));
    }

    static String code(String code) {
        return code != null && CODE.matcher(code).matches() ? code : "UNKNOWN";
    }

    static String command(String method) {
        return method != null && COMMANDS.contains(method) ? " method=" + method : "";
    }

    private static boolean allowed(String token, boolean history) {
        if (!FIELD.matcher(token).matches()) return false;
        int separator = token.indexOf('=');
        String value = token.substring(separator + 1);
        return switch (token.substring(0, separator)) {
            case "prevMs" -> history && NUMBER.matcher(value).matches();
            case "event" -> history && CODE.matcher(value).matches();
            case "stage" -> STAGES.contains(value);
            case "phase" -> value.matches("acquire|dns|tcp|tls|send|waitHeaders|body|done");
            case "inner" -> EXCEPTION.matcher(value).matches();
            case "method" -> COMMANDS.contains(value);
            case "reason", "cause" -> REASONS.contains(value);
            case "visibility" -> value.equals("unknown") || value.equals("hidden") || value.equals("visible");
            case "error" -> value.equals("unknown") || EXCEPTION.matcher(value).matches();
            case "location" -> LOCATION.matcher(value).matches();
            case "engine" -> value.matches("disabled|absent|failed|empty|ready");
            case "action" -> value.matches("allow|disabled|retain");
            case "result" -> value.matches("CONFIGURE|UNCHANGED|REPLACE|CACHE_ONLY|FAILED") || ENDPOINT.matcher(value).matches();
            case "status" -> NUMBER.matcher(value).matches() || ENDPOINT.matcher(value).matches()
                    || value.equals("unknown") || value.equals(CdpErrors.allowedCode(value));
            case "retry" -> value.equals("manual") || value.equals("auto");
            case "operation" -> value.matches("unknown|COOKIE|VALUES|XHR|DOWNLOAD|NOTIFICATION(_REMOVE|_OPEN)?|CLIPBOARD|CLOSE_SELF|FOCUS_SELF|OPEN_TAB|CLOSE_TAB|ABORT");
            case "kind" -> value.equals("xhr") || value.equals("download");
            case "timeout", "ready", "background", "reused", "network" -> value.equals("true") || value.equals("false");
            case "target" -> value.equals("root") || value.equals("child");
            case "wait" -> value.matches("navigating|history|opening|tree|parent|other");
            case "pending" -> value.equals("true") || value.equals("false") || NUMBER.matcher(value).matches();
            case "attempt", "attempts", "elapsedMs", "managed", "durationMs", "generation", "delayMs", "retryMs",
                    "calls", "connects", "acquireMs", "dnsMs", "tcpMs", "tlsMs", "sendMs", "waitHeadersMs", "bodyMs",
                    "count", "transferMs", "revision", "missed", "pulls", "pushes", "documentMs", "workerMs",
                    "deliveryMs", "rules", "failed", "foregroundMs", "epoch",
                    "inflight", "sent", "early", "tree" -> NUMBER.matcher(value).matches();
            default -> false;
        };
    }

    private static String fields(String fields) {
        if (fields == null || fields.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (String token : fields.split("\\s+", 25)) {
            if (out.length() + token.length() > 440) break;
            if (allowed(token, false)) out.append(' ').append(token);
        }
        return out.toString();
    }

    String context(long now, String code, long trace, int tab, long first, String fields, boolean failure) {
        StringBuilder text = new StringBuilder("run=").append(RUN).append(" code=").append(code(code))
                .append(" trace=").append(trace).append(" tab=").append(tab).append(" sinceMs=").append(first)
                .append(fields(fields));
        if (failure) {
            expire(now);
            int remaining = 5;
            var iterator = marks.descendingIterator();
            while (iterator.hasNext() && remaining > 0) {
                Mark mark = iterator.next();
                if (mark.tab != tab && mark.tab >= 0) continue;
                String part = " prevMs=" + (now - mark.at) / 1_000_000 + " event=" + mark.summary;
                if (text.length() + part.length() > 1024) break;
                text.append(part);
                remaining--;
            }
        }
        return text.toString();
    }

    static long first(Entry previous, long now) {
        if (previous == null) return now;
        int start = previous.context().indexOf("sinceMs=");
        if (start != -1) {
            int end = previous.context().indexOf(' ', start);
            try { return Long.parseLong(previous.context().substring(start + 8, end < 0 ? previous.context().length() : end)); }
            catch (NumberFormatException ignored) { }
        }
        return previous.time();
    }

    static String exception(String detail) {
        if (detail == null || detail.isEmpty()) return "";
        StringBuilder result = new StringBuilder();
        for (String line : detail.split("\n")) {
            if (line.startsWith("位置　") && LOCATION.matcher(line.substring(3)).matches())
                result.append(" location=").append(line.substring(3));
            else if (EXCEPTION.matcher(line.split("[（ ]", 2)[0]).matches())
                result.append(" error=").append(line.split("[（ ]", 2)[0]);
            if (result.length() > 200) break;
        }
        return result.toString();
    }

    String status() { return "run=" + RUN + " moduleEvicted=" + evictions; }

    static String report(String status, List<Entry> entries, List<Entry> network, List<Entry> scripts) {
        StringBuilder out = new StringBuilder("# Chromix diagnostics v1\n# ").append(status)
                .append("\n# Module rows=").append(entries.size()).append(" limit=").append(ModuleLog.LIMIT_EVENTS)
                .append(" time=unix_ms\n");
        for (Entry e : entries) {
            out.append(e.time()).append(' ').append(e.level()).append(' ').append(e.source())
                    .append(" count=").append(e.count());
            String context = e.context();
            var header = HEADER.matcher(context);
            if (header.lookingAt()) {
                out.append(' ').append(header.group());
                for (String token : context.substring(header.end()).split(" ")) {
                    if (allowed(token, true)) out.append(' ').append(token);
                }
            } else {
                out.append(" code=LEGACY");
            }
            out.append('\n');
        }
        if (network != null) {
            var counts = new EnumMap<ModuleLog.RequestStatus, Integer>(ModuleLog.RequestStatus.class);
            for (Entry e : network) counts.merge(e.requestStatus(), 1, Integer::sum);
            out.append("# Network rows=").append(network.size()).append(' ').append(counts).append('\n');
        }
        if (scripts != null) {
            var counts = new EnumMap<Level, Long>(Level.class);
            for (Entry e : scripts) counts.merge(e.level(), e.count(), Long::sum);
            out.append("# Script rows=").append(scripts.size()).append(' ').append(counts).append('\n');
        }
        return out.toString();
    }
}
