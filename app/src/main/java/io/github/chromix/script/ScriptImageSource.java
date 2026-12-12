package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Bounded, cookie-free image transport shared by metadata, commands and notifications. */
final class ScriptImageSource {
    static final int MAX_BYTES = 256 * 1024, MAX_ADDRESS = 350000;
    private static final Set<String> TYPES = Set.of("image/png", "image/jpeg", "image/jpg", "image/gif",
            "image/webp", "image/bmp", "image/x-icon", "image/vnd.microsoft.icon");

    static String address(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_ADDRESS) return "";
        if (ScriptDataUrl.isData(value)) {
            int comma = value.indexOf(',');
            if (comma < 5 || comma > 8192) return "";
            String type = value.substring(5, comma).split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
            return TYPES.contains(type) ? value : "";
        }
        try {
            URI uri = RemoteUrls.webUri(value);
            if (uri == null) return "";
            String result = uri.toASCIIString();
            int fragment = result.indexOf('#');
            return ScriptRemote.url(fragment < 0 ? result : result.substring(0, fragment));
        } catch (IllegalArgumentException invalid) { return ""; }
    }

    static byte[] read(String source, ScriptNetwork.Cancellation cancel) throws IOException {
        cancel.check();
        String address = address(source);
        if (address.isEmpty()) throw new IOException("图片地址无效或不支持");
        if (ScriptDataUrl.isData(address)) {
            ScriptDataUrl image = ScriptDataUrl.decode(address, MAX_BYTES, cancel);
            if (!TYPES.contains(image.mime.split(";", 2)[0].trim().toLowerCase(Locale.ROOT))) throw new IOException("图片类型不支持");
            return image.bytes;
        }
        ScriptNetwork.Response result = ScriptNetwork.fetchPublic(address, "GET", Map.of("Accept", "image/*"), null,
                12000, target -> !address(target).isEmpty(), cancel, MAX_BYTES);
        if (result.status != 200) throw new IOException("图片下载失败");
        return result.bytes;
    }
}
