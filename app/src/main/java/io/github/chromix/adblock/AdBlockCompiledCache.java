// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.content.Context;
import io.github.chromix.BuildConfig;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Set;

/**
 * Per-subscription compiled uBO chunk cache keyed by SHA-256 of engine version + source list content.
 * Skips AST parsing for unchanged subscriptions on cold start and single custom-rule edits.
 */
final class AdBlockCompiledCache {
    private static final String SCHEMA = "v1";
    static final int MAX_CHUNK_BYTES = 48 * 1024 * 1024;
    private final File dir;
    private final String engineFingerprint;

    AdBlockCompiledCache(Context context) {
        this(new File(context.getNoBackupFilesDir(), "adblock_compiled_cache"), engineFingerprint());
    }

    AdBlockCompiledCache(File dir, String engineFingerprint) {
        this.dir = dir;
        this.engineFingerprint = engineFingerprint == null ? "" : engineFingerprint;
    }

    private static String engineFingerprint() {
        try {
            return sha256(AdBlockEngine.resource("bundle.json"));
        } catch (Exception ignored) {
            return String.valueOf(BuildConfig.VERSION_CODE);
        }
    }

    boolean cacheable(JSONObject list) {
        if (list == null) return false;
        String id = list.optString("id");
        return !id.isEmpty() && !"user-rules".equals(id);
    }

    String keyFor(JSONObject list) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            update(md, SCHEMA);
            update(md, engineFingerprint);
            update(md, list.optString("id"));
            update(md, list.optBoolean("trusted") ? "1" : "0");
            update(md, list.optString("finalURL"));
            update(md, list.optString("text"));
            JSONArray docs = list.optJSONArray("documents");
            if (docs != null) {
                for (int i = 0; i < docs.length(); i++) {
                    JSONObject doc = docs.optJSONObject(i);
                    if (doc == null) continue;
                    update(md, doc.optString("url"));
                    update(md, doc.optString("text"));
                }
            }
            return hex(md.digest());
        } catch (Exception ignored) {
            return null;
        }
    }

    String read(String key) {
        if (key == null || key.isEmpty()) return null;
        File file = new File(dir, key + ".json");
        if (!file.isFile() || file.length() <= 0 || file.length() > MAX_CHUNK_BYTES) return null;
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        }
    }

    void write(String key, String chunkJson) {
        if (key == null || key.isEmpty() || chunkJson == null) return;
        byte[] bytes = chunkJson.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > MAX_CHUNK_BYTES) return;
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File tmp = new File(dir, key + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            File target = new File(dir, key + ".json");
            if (!tmp.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Exception ignored) { }
    }

    void invalidate(String key) {
        if (key == null || key.isEmpty()) return;
        File file = new File(dir, key + ".json");
        if (file.isFile()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    void pruneExcept(Set<String> keepKeys) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (name.endsWith(".tmp")) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                continue;
            }
            if (!name.endsWith(".json")) continue;
            String key = name.substring(0, name.length() - 5);
            if (!keepKeys.contains(key)) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    private static void update(MessageDigest md, String value) {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        md.update(bytes);
        md.update((byte) 0);
    }

    private static String sha256(String value) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(value.getBytes(StandardCharsets.UTF_8));
        return hex(md.digest());
    }

    private static String hex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = digits[v >>> 4];
            out[i * 2 + 1] = digits[v & 0x0F];
        }
        return new String(out);
    }
}
