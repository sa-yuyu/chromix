package io.github.chromix.script;

import org.json.JSONObject;
import java.util.Iterator;

/** Validate the GM persistence wire format, including older JSON wrappers in backups. */
final class ScriptValues {
    static final String UNDEFINED = "{}";
    static final int MAX_KEYS = 1024;
    static final int MAX_KEY_CHARS = 1024;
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
        if (key == null || key.length() > MAX_KEY_CHARS) {
            throw new IllegalArgumentException("脚本存储键名超过 1024 字符");
        }
        if (!(encoded instanceof String)) throw new IllegalArgumentException("无效的脚本存储值");
        String raw = (String) encoded;
        if (raw.startsWith("s") || raw.equals("btrue") || raw.equals("bfalse")
                || raw.equals("nNaN") || raw.equals("nInfinity") || raw.equals("n-Infinity")
                || raw.equals("onull") || raw.equals("oundefined")) return raw;
        if (raw.startsWith("n") && raw.matches("n-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
                && Double.isFinite(Double.parseDouble(raw.substring(1)))) return raw;
        if (raw.startsWith("o{") || raw.startsWith("o[")) {
            var reader = new org.json.JSONTokener(raw.substring(1));
            Object object = reader.nextValue();
            if ((object instanceof JSONObject || object instanceof org.json.JSONArray) && reader.nextClean() == 0) {
                // Preserve the original encoding. Object text is parsed as data only in gm-values.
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

    static JSONObject validate(JSONObject values) throws Exception {
        return ScriptValueBatch.empty().change(values, null).json();
    }
}
