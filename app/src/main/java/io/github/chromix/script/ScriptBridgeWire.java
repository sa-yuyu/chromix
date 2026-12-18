package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.function.Consumer;

/** Bounded wire frames, independent of the size of a GM value or request body. */
final class ScriptBridgeWire {
    static final int CHARS = 576 * 1024;
    static final int MAX_BODY_BYTES = 16 * 1024 * 1024;
    static final int MAX_BASE64_CHARS = (MAX_BODY_BYTES + 2) / 3 * 4;
    // A full upload occupies its own batch. Reserve space for metadata and diagnostics.
    static final int MAX_TRANSFER_CHARS = MAX_BASE64_CHARS + 512 * 1024;
    interface Evaluator { void call(String method, JSONArray args, Consumer<Object> callback); }
    static void exchange(String token, String id, JSONArray args, Evaluator evaluator, Consumer<Object> result) {
        new Transfer(token, id, args.toString(), evaluator, result).send();
    }
    private static final class Transfer {
        final String token, id, input;
        final Evaluator evaluator;
        final Consumer<Object> result;
        final StringBuilder output = new StringBuilder();
        int offset;
        Transfer(String token, String id, String input, Evaluator evaluator, Consumer<Object> result) {
            this.token = token; this.id = id; this.input = input; this.evaluator = evaluator; this.result = result;
        }
        void send() {
            int boundary = (int) Math.min(input.length(), (long) offset + CHARS);
            if (boundary < input.length() && Character.isHighSurrogate(input.charAt(boundary - 1))) boundary--;
            final int end = boundary;
            JSONArray args = new JSONArray().put(token).put(id).put(offset).put(input.substring(offset, end)).put(end == input.length());
            call("exchangeWire", args, 0, value -> {
                if (value == null) { result.accept(null); return; }
                try {
                    JSONObject reply = new JSONObject((String) value);
                    if (reply.getInt("next") != end) throw new IllegalStateException("GM wire offset");
                    offset = end;
                    if (end < input.length()) send(); else read(reply);
                } catch (Exception error) { result.accept(null); }
            });
        }
        void read(JSONObject reply) throws Exception {
            String chunk = reply.getString("chunk");
            if (chunk.length() > CHARS || reply.getInt("offset") != output.length()
                    || output.length() + chunk.length() > MAX_TRANSFER_CHARS
                    || !reply.getBoolean("done") && chunk.isEmpty()) throw new IllegalStateException("GM wire reply");
            output.append(chunk);
            if (reply.getBoolean("done")) { result.accept(output.toString()); return; }
            call("readWire", new JSONArray().put(token).put(id).put(output.length()), 0, value -> {
                if (value == null) { result.accept(null); return; }
                try { read(new JSONObject((String) value)); } catch (Exception error) { result.accept(null); }
            });
        }
        void call(String method, JSONArray args, int retry, Consumer<Object> callback) {
            evaluator.call(method, args, value -> {
                if (value == null && retry < 1) call(method, args, retry + 1, callback);
                else callback.accept(value);
            });
        }
    }
}
