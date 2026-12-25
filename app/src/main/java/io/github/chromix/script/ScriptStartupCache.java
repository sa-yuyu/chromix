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

/**
 * Bounded, connection-independent shared cache of compiled metadata prefixes for early-bootstrap.
 * Shared across tabs (never removed on first read) and invalidated when content changes or cleared.
 * Never caches GM values or per-tab secrets.
 */
final class ScriptStartupCache {
    static final int LIMIT = 16 * 1024 * 1024;
    private static final int DIGEST = 32;

    record CompiledPrefix(String text, String blobKey) {}
    private record CachedPrefix(ScriptStore.Entry entry, CompiledPrefix compiled) {}

    private final LinkedHashMap<String, CachedPrefix> ready = new LinkedHashMap<>(16, 0.75f, true);
    private int retainedChars;
    private volatile boolean prewarmExpired;

    static String blobKey(String namespace, String asciiText) {
        if (asciiText == null) return null;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(asciiText.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(namespace.length() + 1 + digest.length * 2 + 12);
            out.append(namespace).append(':').append(asciiText.length()).append(':');
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b & 255));
            return out.toString();
        } catch (Exception impossible) {
            return namespace + ":" + asciiText.length() + ":" + asciiText.hashCode();
        }
    }

    void expire() {
        prewarmExpired = true;
    }

    synchronized void clear() {
        prewarmExpired = true;
        ready.clear();
        retainedChars = 0;
    }

    synchronized CompiledPrefix getCompiled(ScriptStore.Entry entry) {
        if (entry == null) return null;
        CachedPrefix cached = ready.get(entry.id);
        if (cached == null) return null;
        if (!cached.entry.sameContent(entry)) {
            ready.remove(entry.id);
            retainedChars -= cached.compiled.text.length();
            return null;
        }
        return cached.compiled;
    }

    synchronized String get(ScriptStore.Entry entry) {
        CompiledPrefix compiled = getCompiled(entry);
        return compiled == null ? null : compiled.text;
    }

    synchronized CompiledPrefix putCompiled(ScriptStore.Entry entry, String prefix) {
        if (entry == null || prefix == null) return null;
        CompiledPrefix compiled = new CompiledPrefix(prefix, blobKey("pfx", prefix));
        if (prefix.length() > LIMIT) return compiled;
        CachedPrefix previous = ready.remove(entry.id);
        if (previous != null) retainedChars -= previous.compiled.text.length();
        while (retainedChars + prefix.length() > LIMIT && !ready.isEmpty()) {
            var it = ready.entrySet().iterator();
            CachedPrefix evicted = it.next().getValue();
            it.remove();
            retainedChars -= evicted.compiled.text.length();
        }
        ready.put(entry.id, new CachedPrefix(entry, compiled));
        retainedChars += prefix.length();
        return compiled;
    }

    synchronized void put(ScriptStore.Entry entry, String prefix) {
        putCompiled(entry, prefix);
    }

    synchronized void retain(Collection<String> keepIds) {
        var it = ready.entrySet().iterator();
        while (it.hasNext()) {
            var item = it.next();
            if (!keepIds.contains(item.getKey())) {
                retainedChars -= item.getValue().compiled.text.length();
                it.remove();
            }
        }
    }

    synchronized int retainedChars() { return retainedChars; }

    void prepare(Context context, ScriptStore store) {
        if (prewarmExpired || !store.allowed("global")) return;
        long revision = store.scriptConfigurationRevision();
        File dir = new File(context.getCacheDir(), "chromix-script-v1");
        Set<String> keep = new HashSet<>();
        int remaining = LIMIT;
        for (ScriptStore.Entry entry : store.all()) {
            if (prewarmExpired || store.scriptConfigurationRevision() != revision) return;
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
                    if (prewarmExpired) return;
                    write(file, key, prefix);
                }
                remaining -= prefix.length();
                keep.add(file.getName());
                if (prewarmExpired) return;
                put(entry, prefix);
            } catch (Exception ignored) { /* A miss uses normal preparation, including dependency loading. */ }
        }
        File[] stale = dir.listFiles((d, name) -> name.endsWith(".bin") && !keep.contains(name));
        if (stale != null) for (File file : stale) file.delete();
    }

    // The opening quote and brace belong to the prefix. Only join JSON objects generated here.
    static String compile(JSONObject config) {
        String json = config.toString();
        StringBuilder out = new StringBuilder(json.length() + 16);
        out.append('"');
        ScriptSource.appendQuotedAsciiJsonContent(out, json, 0, json.length() - 1);
        out.append(',');
        return out.toString();
    }

    static String argument(String prefix, JSONObject dynamic, String values) {
        // Keep the snapshot opaque until a matching document installs the script.
        String dyn = dynamic.toString();
        int capacity = (prefix == null ? 0 : prefix.length()) + dyn.length()
                + (values == null ? 0 : values.length()) + 32;
        StringBuilder out = new StringBuilder(capacity);
        if (prefix == null) {
            ScriptSource.appendQuotedAsciiJson(out, dyn, 0, dyn.length());
        } else {
            out.append(prefix);
            ScriptSource.appendQuotedAsciiJsonContent(out, dyn, 1, dyn.length());
            out.append('"');
        }
        if (values != null) {
            out.append(',');
            ScriptSource.appendQuotedAsciiJson(out, values, 0, values.length());
        }
        return out.toString();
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
