package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;

/** Bounded HTTP and data dependencies in metadata order; HTTP integrity is checked before execution. */
final class ScriptDependencies {
    static final int CACHE_FORMAT = 3;
    static final int MAX_ITEMS = 256;
    static final int MAX_ITEM_BYTES = 8 * 1024 * 1024;
    static final int MAX_TOTAL_BYTES = 16 * 1024 * 1024;
    // JSON escaping and the text + base64 resource representation can exceed raw bytes.
    static final int MAX_CACHE_BYTES = 128 * 1024 * 1024;
    private record Dependency(String name, String address) {}

    /** Distinguishes transient network/server errors from deterministic validation failures. */
    static boolean isRetryable(Throwable failure) {
        if (failure == null) return false;
        if (failure instanceof java.io.IOException) return true;
        if (failure instanceof IllegalArgumentException) {
            String message = failure.getMessage();
            if (message != null && message.startsWith("依赖下载 HTTP ")) {
                try {
                    int status = Integer.parseInt(message.substring("依赖下载 HTTP ".length()).trim());
                    return status == 408 || status == 429 || status >= 500;
                } catch (NumberFormatException ignored) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    // Resolve only against the saved installation URL, never against the active tab.
    static String resolve(String sourceUrl, String address) {
        if (address == null || address.trim().isEmpty() || address.startsWith("#")) {
            throw new IllegalArgumentException("依赖地址无效 / Invalid dependency URL");
        }
        if (ScriptDataUrl.isData(address)) return address;
        URI uri;
        try {
            uri = URI.create(address);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("依赖地址无效 / Invalid dependency URL");
        }
        if (!uri.isAbsolute()) {
            if (sourceUrl == null || sourceUrl.isEmpty()) {
                throw new IllegalArgumentException("相对依赖缺少脚本来源 / Relative dependency requires an installation URL");
            }
            URI base = URI.create(ScriptRemote.url(sourceUrl));
            // URI.resolve drops the file name for query-only references.
            uri = address.startsWith("?") ? URI.create(base.toString().split("[?]", 2)[0] + address)
                    : base.resolve(uri);
        }
        String fragment = uri.getRawFragment();
        String target = ScriptRemote.url(uri.toString().split("#", 2)[0]);
        return fragment == null ? target : target + "#" + fragment;
    }

    static JSONObject load(UserScript script, ScriptNetwork.Cancellation cancel) throws Exception {
        return load(script, "", cancel);
    }

    static JSONObject load(UserScript script, String sourceUrl, ScriptNetwork.Cancellation cancel) throws Exception {
        JSONArray requires = new JSONArray(); JSONObject resources = new JSONObject();
        int count = script.values("require").size() + script.values("resource").size(), total = 0;
        if (count > MAX_ITEMS) throw new IllegalArgumentException("最多 " + MAX_ITEMS + " 项依赖和资源");
        var dependencies = new ArrayList<Dependency>(count);
        for (String url : script.values("require")) dependencies.add(new Dependency(null, resolve(sourceUrl, url)));
        script.resources(true).forEach((key, url) -> dependencies.add(new Dependency(key, resolve(sourceUrl, url))));
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        for (Dependency dependency : dependencies) {
            cancel.check();
            String name = dependency.name(), address = dependency.address();
            boolean inline = ScriptDataUrl.isData(address);
            String integrity = inline ? null : URI.create(address).getRawFragment();
            long remaining = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) throw new java.net.SocketTimeoutException("依赖加载超时");
            int limit = Math.min(MAX_ITEM_BYTES, MAX_TOTAL_BYTES - total);
            byte[] bytes; String mime;
            if (inline) {
                ScriptDataUrl decoded = ScriptDataUrl.decode(address, limit, cancel);
                bytes = decoded.bytes; mime = decoded.mime;
            } else {
                ScriptNetwork.Response response = ScriptNetwork.fetchPublic(address.split("#", 2)[0], "GET", Map.of(), null,
                        (int) Math.min(30000, remaining), value -> true, cancel, limit);
                if (response.status != 200) throw new IllegalArgumentException("依赖下载 HTTP " + response.status);
                bytes = response.bytes; mime = response.mime;
            }
            total += bytes.length;
            if (total > MAX_TOTAL_BYTES) throw new IllegalArgumentException("依赖与资源总计超过 16 MiB");
            if (integrity != null) verify(bytes, integrity);
            cancel.check();
            if (System.nanoTime() >= deadline) throw new java.net.SocketTimeoutException("依赖加载超时");
            if (name == null) {
                requires.put(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().replaceFirst("^\\uFEFF", ""));
            } else {
                // VM decodes resource text with TextDecoder's UTF-8 default. MIME and
                // charset parameters are still preserved in URLs and Blob.type.
                JSONObject item = new JSONObject().put("text", new String(bytes, StandardCharsets.UTF_8).replaceFirst("^\\uFEFF", ""))
                        .put("mime", mime).put("url", "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes));
                // The original data URL already lives in script.info.resources. Keep
                // only its kind here so a large inline resource is not cached twice.
                if (inline) item.put("inline", true);
                resources.put(name, item);
            }
        }
        cancel.check();
        return new JSONObject().put("format", CACHE_FORMAT).put("requires", requires).put("resources", resources);
    }

    static void verify(byte[] bytes, String integrity) throws Exception {
        String[] parts = integrity.split("=", 2);
        if (parts.length != 2 || !Set.of("sha256", "sha384", "sha512").contains(parts[0])) {
            throw new IllegalArgumentException("不支持的依赖完整性声明");
        }
        byte[] digest = MessageDigest.getInstance(parts[0].replace("sha", "SHA-")).digest(bytes);
        StringBuilder hex = new StringBuilder();
        for (byte value : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        if (!hex.toString().equalsIgnoreCase(parts[1]) && !Base64.getEncoder().encodeToString(digest).equals(parts[1])) {
            throw new IllegalArgumentException("依赖完整性校验失败");
        }
    }
}
