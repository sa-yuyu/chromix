// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/** Typed CDP transport/protocol exceptions and unified error classification shared across subsystems. */
public final class CdpErrors {
    private CdpErrors() {}

    public static final class ProtocolException extends IOException {
        public final int code;
        public final String protocolMessage;

        public ProtocolException(int code, String protocolMessage) {
            super("Chrome 拒绝协议调用（" + code
                    + (protocolMessage == null || protocolMessage.isEmpty() ? "" : ": " + protocolMessage) + "）");
            this.code = code;
            this.protocolMessage = protocolMessage == null ? "" : protocolMessage;
        }
    }

    public static final class SessionDetachedException extends IOException {
        public SessionDetachedException() { super("iframe 已分离"); }
    }

    public static final class ServiceUnavailableException extends IOException {
        private final String attempts;
        private final String fields;
        public ServiceUnavailableException(String message, Throwable cause) {
            super(message, cause);
            attempts = "";
            fields = "";
        }
        ServiceUnavailableException(String processAttempt, String defaultAttempt, Throwable cause) {
            super("Chrome 本地脚本预注册服务不可用", cause);
            fields = attemptFields("status=process", processAttempt) + attemptFields("result=default", defaultAttempt);
            attempts = "\n进程入口　" + processAttempt + "\n默认入口　" + defaultAttempt;
        }
    }

    // The human-readable attempt descriptions are internal to connect(). Only known
    // stage names and errno values may cross into the report.
    private static String attemptFields(String key, String attempt) {
        String[] parts = attempt.split(" · ", 2);
        String stage = switch (parts[0]) {
            case "建立本地连接" -> "connect";
            case "配置本地连接" -> "configure";
            case "校验服务归属" -> "peer";
            case "调试服务不属于当前 Chrome" -> "wrong_peer";
            case "打开调试数据流" -> "stream";
            default -> "unknown";
        };
        String errno = parts.length == 2 ? allowedCode(parts[1]) : "未知";
        return " " + key + "_" + stage + "_" + errnoField(errno);
    }

    private static String errnoField(String value) { return "未知".equals(value) ? "unknown" : value; }

    /** Machine fields for diagnostics. Never derive a cause from exception messages. */
    public static String fields(Throwable error) {
        Throwable root = unwrap(error);
        if (root == null) return "error=unknown";
        String evidence = DiagnosticTimeline.exception(ModuleLog.failureDetails(root)).trim();
        if (evidence.isEmpty()) evidence = "error=unknown";
        if (root instanceof ServiceUnavailableException service) return evidence + service.fields;
        if (root instanceof ProtocolException protocol) return evidence + " status=" + protocol.code;
        if (root instanceof CdpClient.CommandTimeoutException || root instanceof java.util.concurrent.TimeoutException
                || root instanceof java.net.SocketTimeoutException) return evidence + " timeout=true";
        if (root instanceof HttpStatusCarrier http) return evidence + " status=" + http.httpStatus();
        if (root instanceof IOException) return evidence + " status=" + errnoField(systemError(root));
        return evidence;
    }

    /** Do not retain server text, URL-bearing exception messages or process/socket identifiers. */
    public static String diagnostic(Throwable error) {
        Throwable root = unwrap(error);
        if (root instanceof ServiceUnavailableException unavailable)
            return "Chrome 本地脚本预注册服务不可用" + unavailable.attempts + "\n" + ModuleLog.failureDetails(root);
        String detail = ModuleLog.failureDetails(root);
        if (root instanceof ProtocolException protocol)
            return "Chrome 拒绝协议调用（" + protocol.code + "）\n" + detail;
        if (root instanceof CdpClient.CommandTimeoutException || root instanceof java.util.concurrent.TimeoutException)
            return "等待操作完成超时\n" + detail;
        if (root instanceof IOException) detail += "\n系统错误码　" + systemError(root);
        return detail;
    }

    static String systemError(Throwable failure) {
        for (int depth = 0; depth < 5 && failure != null; depth++, failure = failure.getCause()) {
            if (failure instanceof android.system.ErrnoException os) {
                String code = android.system.OsConstants.errnoName(os.errno);
                if (code != null) return allowedCode(code);
            }
        }
        return "未知";
    }

    static String allowedCode(String name) {
        return switch (name) {
            case "ECONNREFUSED", "ENOENT", "EACCES", "EPERM", "ETIMEDOUT", "ECONNRESET",
                    "EPIPE", "EBADF", "EAGAIN", "ENOTCONN", "ECONNABORTED", "EMFILE", "ENFILE",
                    "ENOBUFS", "EINTR", "EIO", "ENOMEM", "EINVAL" -> name;
            default -> "未知";
        };
    }

    public static Throwable unwrap(Throwable error) {
        while ((error instanceof ExecutionException || error instanceof CompletionException) && error.getCause() != null) {
            error = error.getCause();
        }
        return error;
    }

    public static String message(Throwable failure) {
        if (failure == null) return "";
        failure = unwrap(failure);
        String text = failure.getMessage();
        // WebView can append the failing source line (the entire minified bundle).
        if (text != null) {
            int end = 0;
            while (end < text.length() && end < 500 && text.charAt(end) != '\n' && text.charAt(end) != '\r') end++;
            text = text.substring(0, end).trim();
            if (!text.isEmpty()) return text;
        }
        return failure.getClass().getSimpleName();
    }

    public static boolean isServiceUnavailable(Throwable error) {
        return unwrap(error) instanceof ServiceUnavailableException;
    }

    public static boolean isGoneTarget(Throwable error) {
        int depth = 0;
        for (Throwable cur = error; cur != null && depth++ < 16; cur = cur.getCause()) {
            if (cur instanceof SessionDetachedException) return true;
            if (cur instanceof ProtocolException pe) {
                if (pe.code == -32001) return true;
                String msg = pe.protocolMessage.toLowerCase(Locale.ROOT);
                if (msg.contains("session with given id")
                        || msg.contains("no target with given id")
                        || msg.contains("target closed")) {
                    return true;
                }
            }
        }
        Throwable root = unwrap(error);
        String text = message(root).toLowerCase(Locale.ROOT);
        return text.contains("-32001")
                || text.contains("session with given id")
                || text.contains("no target with given id")
                || text.contains("target closed");
    }

    public static boolean isAlreadyRemoved(Throwable error) {
        if (isGoneTarget(error)) return true;
        Throwable root = unwrap(error);
        String text = (root instanceof ProtocolException pe ? pe.protocolMessage : message(root)).toLowerCase(Locale.ROOT);
        return text.contains("not found")
                || text.contains("does not exist")
                || text.contains("invalid identifier")
                || text.contains("no script");
    }

    public static boolean isStaleRequest(Throwable error) {
        if (isGoneTarget(error)) return true;
        Throwable root = unwrap(error);
        if (!(root instanceof ProtocolException pe)) return false;
        String text = pe.protocolMessage.toLowerCase(Locale.ROOT);
        return text.contains("invalid interceptionid") || text.contains("invalid requestid")
                || text.contains("no resource with given identifier found")
                || text.contains("request is already handled") || text.contains("request already handled");
    }
}
