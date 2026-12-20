package io.github.chromix.script;

import org.json.JSONObject;
import java.util.Iterator;

/** Validate the GM persistence wire format, including older JSON wrappers in backups. */
final class ScriptValues {
    static final String UNDEFINED = "{}";
    static final int MAX_TOTAL_BYTES = 8 * 1024 * 1024;

    static JSONObject difference(JSONObject previous, JSONObject next) throws Exception {
        JSONObject patch = new JSONObject();
        for (Iterator<String> keys = next.keys(); keys.hasNext();) {
            String key = keys.next(); Object value = next.get(key);
            if (previous == null || !value.equals(previous.opt(key))) patch.put(key, value);
        }
        if (previous != null) for (Iterator<String> keys = previous.keys(); keys.hasNext();) {
            String key = keys.next(); if (!next.has(key)) patch.put(key, JSONObject.NULL);
        }
        return patch;
    }
    static int utf8Length(String text) {
        int bytes = 0;
        for (int i = 0, len = text.length(); i < len; i++) {
            char c = text.charAt(i);
            if (c < 0x80) bytes++;
            else if (c < 0x800) bytes += 2;
            else if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(text.charAt(i + 1))) {
                bytes += 4;
                i++;
            } else bytes += 3;
        }
        return bytes;
    }

    static int entryBytes(String key, String normalized) {
        return utf8Length(key) + utf8Length(normalized);
    }

    static String validateEntry(String key, Object encoded) throws Exception {
        if (key == null) throw new IllegalArgumentException("无效的存储键");
        if (!(encoded instanceof String)) throw new IllegalArgumentException("无效的脚本存储值");
        String raw = (String) encoded;
        if (raw.startsWith("s") || raw.equals("btrue") || raw.equals("bfalse")
                || raw.equals("nNaN") || raw.equals("nInfinity") || raw.equals("n-Infinity")
                || raw.equals("onull") || raw.equals("oundefined")) return raw;
        if (raw.startsWith("n") && raw.matches("n-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
                && Double.isFinite(Double.parseDouble(raw.substring(1)))) return raw;
        if (raw.startsWith("o{") || raw.startsWith("o[")) {
            String json = raw.substring(1);
            if (isStrictJsonContainer(json)) {
                // Preserve exact serialized bytes once verified as strict RFC 8259 JSON.
                return raw;
            }
            throw new IllegalArgumentException("无效的脚本存储编码");
        }
        org.json.JSONTokener parser = new org.json.JSONTokener((String) encoded);
        Object parsed = parser.nextValue();
        if (!(parsed instanceof JSONObject) || parser.nextClean() != 0) {
            throw new IllegalArgumentException("无效的脚本存储编码");
        }
        JSONObject wrapper = (JSONObject) parsed;
        if (wrapper.length() > 1 || (wrapper.length() == 1 && !wrapper.has("value"))) {
            throw new IllegalArgumentException("无效的脚本存储编码");
        }
        // Android's JSON reader is lenient. Re-encode so the renderer always receives valid JSON.
        return wrapper.toString();
    }

    /** Strict RFC 8259 validator for object/array roots so lenient org.json syntax cannot reach JSON.parse. */
    private static boolean isStrictJsonContainer(String input) {
        StrictJson validator = new StrictJson(input);
        return validator.parseContainer() && validator.atEnd();
    }

    private static final class StrictJson {
        private static final int MAX_DEPTH = 1000;
        private final String s;
        private int i;
        private int depth;

        StrictJson(String s) { this.s = s; }

        boolean atEnd() { skipWs(); return i == s.length(); }

        boolean parseContainer() {
            skipWs();
            if (i >= s.length()) return false;
            char c = s.charAt(i);
            return c == '{' ? parseObject() : c == '[' && parseArray();
        }

        private void skipWs() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
                else break;
            }
        }

        private boolean parseValue() {
            skipWs();
            if (i >= s.length()) return false;
            char c = s.charAt(i);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (c == 't') return consume("true");
            if (c == 'f') return consume("false");
            if (c == 'n') return consume("null");
            return (c == '-' || (c >= '0' && c <= '9')) && parseNumber();
        }

        private boolean parseObject() {
            if (++depth > MAX_DEPTH) return false;
            i++; // '{'
            skipWs();
            if (i < s.length() && s.charAt(i) == '}') { i++; depth--; return true; }
            while (true) {
                skipWs();
                if (!parseString()) return false;
                skipWs();
                if (i >= s.length() || s.charAt(i) != ':') return false;
                i++;
                if (!parseValue()) return false;
                skipWs();
                if (i >= s.length()) return false;
                char c = s.charAt(i++);
                if (c == '}') { depth--; return true; }
                if (c != ',') return false;
            }
        }

        private boolean parseArray() {
            if (++depth > MAX_DEPTH) return false;
            i++; // '['
            skipWs();
            if (i < s.length() && s.charAt(i) == ']') { i++; depth--; return true; }
            while (true) {
                if (!parseValue()) return false;
                skipWs();
                if (i >= s.length()) return false;
                char c = s.charAt(i++);
                if (c == ']') { depth--; return true; }
                if (c != ',') return false;
            }
        }

        private boolean parseString() {
            if (i >= s.length() || s.charAt(i) != '"') return false;
            i++;
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return true;
                if (c < 0x20) return false;
                if (c == '\\') {
                    if (i >= s.length()) return false;
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> { }
                        case 'u' -> {
                            if (i + 4 > s.length()) return false;
                            for (int k = 0; k < 4; k++) {
                                char h = s.charAt(i++);
                                if (!((h >= '0' && h <= '9') || (h >= 'a' && h <= 'f') || (h >= 'A' && h <= 'F'))) return false;
                            }
                        }
                        default -> { return false; }
                    }
                }
            }
            return false;
        }

        private boolean parseNumber() {
            if (s.charAt(i) == '-') {
                i++;
                if (i >= s.length()) return false;
            }
            char c = s.charAt(i);
            if (c == '0') {
                i++;
            } else if (c >= '1' && c <= '9') {
                while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            } else {
                return false;
            }
            if (i < s.length() && s.charAt(i) == '.') {
                i++;
                int start = i;
                while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
                if (i == start) return false;
            }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                i++;
                if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) i++;
                int start = i;
                while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
                if (i == start) return false;
            }
            return true;
        }

        private boolean consume(String literal) {
            if (!s.startsWith(literal, i)) return false;
            i += literal.length();
            return true;
        }
    }

    static JSONObject validate(JSONObject values) throws Exception {
        return ScriptValueBatch.empty().change(values, null).json();
    }
}
