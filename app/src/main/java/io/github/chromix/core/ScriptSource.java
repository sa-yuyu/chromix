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
            else out.append('\\').append('u').append(HEX[unit >>> 12]).append(HEX[unit >>> 8 & 15])
                    .append(HEX[unit >>> 4 & 15]).append(HEX[unit & 15]);
        }
        return out.toString();
    }

    public static String requireAscii(String source) {
        for (int i = 0; i < source.length(); i++) if (source.charAt(i) > 0x7f)
            throw new IllegalStateException("预注册配置未正确转义，已停止发送以避免浏览器无响应");
        return source;
    }
}
