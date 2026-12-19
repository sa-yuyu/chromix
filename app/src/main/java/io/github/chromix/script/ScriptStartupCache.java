package io.github.chromix.script;

import io.github.chromix.core.ScriptSource;
import android.content.Context;
import io.github.chromix.BuildConfig;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Connection-independent metadata prefix for early-bootstrap. Never caches GM values. */
final class ScriptStartupCache {
    private static final int LIMIT = 16 * 1024 * 1024;
    private static final int DIGEST = 32;
    private final Map<ScriptStore.Entry, String> ready = new ConcurrentHashMap<>();
    private volatile boolean expired;

    void expire() {
        expired = true;
        ready.clear();
    }

    String take(ScriptStore.Entry entry) { return ready.remove(entry); }

    void prepare(Context context, ScriptStore store) {
        if (expired || !store.allowed("global")) return;
        long revision = store.scriptConfigurationRevision();
        File dir = new File(context.getCacheDir(), "chromix-script-v1");
        Set<String> keep = new HashSet<>();
        int remaining = LIMIT;
        for (ScriptStore.Entry entry : store.all()) {
            if (expired || store.scriptConfigurationRevision() != revision) return;
            if (!entry.enabled || !entry.script.limitations.isEmpty()) continue;
            try {
                boolean deps = !entry.script.values("require").isEmpty() || !entry.script.values("resource").isEmpty();
                String payload = deps ? store.assetPayload(entry) : "";
                if (payload == null || payload.length() + entry.script.source.length() > remaining) continue;
                byte[] key = key(entry, payload);
                File file = new File(dir, UUID.nameUUIDFromBytes(key) + ".bin");
                String prefix = read(file, key, remaining);
                if (prefix == null) {
                    JSONObject assets = deps ? ScriptAssetCache.decodeAssets(payload) : ScriptDependencies.load(entry.script, entry.sourceUrl, new ScriptNetwork.Cancellation());
                    if (assets == null) continue;
                    prefix = compile(ScriptConfiguration.build(entry, assets));
                    if (prefix.length() > remaining) continue;
                    if (expired) return;
                    write(file, key, prefix);
                }
                remaining -= prefix.length();
                keep.add(file.getName());
                ready.put(entry, prefix);
                if (expired) { ready.clear(); return; }
            } catch (Exception ignored) { /* A miss uses normal preparation, including dependency loading. */ }
        }
        File[] stale = dir.listFiles((d, name) -> name.endsWith(".bin") && !keep.contains(name));
        if (stale != null) for (File file : stale) file.delete();
    }

    // The opening quote and brace belong to the prefix. Only join JSON objects generated here.
    static String compile(JSONObject config) {
        String json = config.toString();
        String quoted = ScriptSource.asciiJson(JSONObject.quote(json.substring(0, json.length() - 1)));
        return quoted.substring(0, quoted.length() - 1) + ",";
    }

    static String argument(String prefix, JSONObject dynamic, String values) {
        // Keep the snapshot opaque until a matching document installs the script.
        String quoted = ScriptSource.asciiJson(JSONObject.quote(dynamic.toString()));
        String metadata = prefix == null ? quoted : prefix + quoted.substring(2);
        return values == null ? metadata : metadata + "," + ScriptSource.asciiJson(JSONObject.quote(values));
    }

    static byte[] key(ScriptStore.Entry entry, String payload) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        for (String part : List.of("script-config-v4", BuildConfig.VERSION_NAME, String.valueOf(ScriptDependencies.CACHE_FORMAT),
                entry.id, entry.sourceUrl, String.valueOf(entry.updatedAt), entry.script.runAt, entry.script.source, payload)) {
            byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
            for (int shift = 24; shift >= 0; shift -= 8) hash.update((byte)(bytes.length >>> shift));
            hash.update(bytes);
        }
        return hash.digest();
    }

    private static byte[] checksum(byte[] key, byte[] body) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        hash.update(key);
        return hash.digest(body);
    }

    static String read(File file, byte[] key, int limit) {
        long length = file.length() - DIGEST;
        if (length <= 0 || length > limit) return null;
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            byte[] expected = new byte[DIGEST], body = new byte[(int) length];
            in.readFully(expected);
            in.readFully(body);
            if (in.read() != -1 || !MessageDigest.isEqual(expected, checksum(key, body))) return null;
            return new String(body, StandardCharsets.US_ASCII);
        } catch (Exception ignored) { return null; }
    }

    static void write(File file, byte[] key, String prefix) throws Exception {
        File dir = file.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        File temp = File.createTempFile("script", ".tmp", dir);
        try {
            byte[] bytes = prefix.getBytes(StandardCharsets.US_ASCII);
            try (OutputStream out = new FileOutputStream(temp)) {
                out.write(checksum(key, bytes));
                out.write(bytes);
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { temp.delete(); }
    }
}
