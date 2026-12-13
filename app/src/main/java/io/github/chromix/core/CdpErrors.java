// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.json.JSONObject;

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
        public ServiceUnavailableException(String message, Throwable cause) { super(message, cause); }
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

    public static String formatJsException(String session, JSONObject details) {
        String text = details.optString("text", "Uncaught");
        JSONObject ex = details.optJSONObject("exception");
        String desc = ex == null ? "" : ex.optString("description");
        if (!desc.isEmpty()) {
            int nl = desc.indexOf('\n');
            if (nl > 0) desc = desc.substring(0, nl);
            if (desc.length() > 160) desc = desc.substring(0, 160) + "…";
            text = desc;
        }
        String url = details.optString("url");
        if (!url.isEmpty()) {
            int slash = url.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < url.length()) url = url.substring(slash + 1);
            if (url.length() > 40) url = url.substring(0, 40);
            text += " @" + url + ":" + (details.optInt("lineNumber") + 1);
        }
        return (session != null && !session.isEmpty() ? "[iframe] " : "") + text;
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
