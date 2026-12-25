package io.github.chromix.core;

/** Encode JSON embedded in JavaScript, before that JavaScript is sent as a CDP source string. */
public final class ScriptSource {
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private ScriptSource() {}

    // The input must already be JSON, not arbitrary JavaScript. Escaping the outer CDP JSON
    // is too late: Chrome decodes it and still converts the entire source through STRING16.
    public static String asciiJson(String json) {
        int first = 0;
        while (first < json.length() && json.charAt(first) <= 0x7f) first++;
        if (first == json.length()) return json;
        StringBuilder out = new StringBuilder(json.length());
        out.append(json, 0, first);
        for (int i = first; i < json.length(); i++) {
            char unit = json.charAt(i);
            if (unit <= 0x7f) out.append(unit);
            else appendUnicodeEscape(out, unit);
        }
        return out.toString();
    }

    /** Single-pass JSON string literal quoting + ASCII escaping, matching org.json.JSONObject.quote. */
    public static String quoteAsciiJson(String raw) {
        StringBuilder out = new StringBuilder(raw.length() + 16);
        appendQuotedAsciiJson(out, raw, 0, raw.length());
        return out.toString();
    }

    /** Appends a quoted ASCII-safe JSON string literal for raw[start..end). */
    public static void appendQuotedAsciiJson(StringBuilder out, String raw, int start, int end) {
        out.append('"');
        appendQuotedAsciiJsonContent(out, raw, start, end);
        out.append('"');
    }

    /** Appends the ASCII-safe JSON-escaped body of raw[start..end) without surrounding quotes. */
    public static void appendQuotedAsciiJsonContent(StringBuilder out, String raw, int start, int end) {
        char previous = 0;
        for (int i = start; i < end; i++) {
            char unit = raw.charAt(i);
            switch (unit) {
                case '\\', '"' -> out.append('\\').append(unit);
                case '/' -> {
                    if (previous == '<') out.append('\\');
                    out.append('/');
                }
                case '\b' -> out.append("\\b");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\f' -> out.append("\\f");
                case '\r' -> out.append("\\r");
                default -> {
                    if (unit < ' ' || unit > 0x7f) appendUnicodeEscape(out, unit);
                    else out.append(unit);
                }
            }
            previous = unit;
        }
    }

    private static void appendUnicodeEscape(StringBuilder out, char unit) {
        out.append('\\').append('u').append(HEX[unit >>> 12]).append(HEX[unit >>> 8 & 15])
                .append(HEX[unit >>> 4 & 15]).append(HEX[unit & 15]);
    }

    public static String requireAscii(String source) {
        for (int i = 0; i < source.length(); i++) if (source.charAt(i) > 0x7f)
            throw new IllegalStateException("预注册配置未正确转义，已停止发送以避免浏览器无响应");
        return source;
    }
}
