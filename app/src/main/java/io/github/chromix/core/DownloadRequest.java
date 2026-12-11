package io.github.chromix.core;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/** Only replayable web GET links can be handed to another application. */
public final class DownloadRequest {
    public static String userAgent(Object value) {
        if (!(value instanceof String text) || text.length() > 1024
                || !text.chars().allMatch(c -> c >= 0x20 && c <= 0x7e)) return null;
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static final int MAX_FILENAME_BYTES = 200;
    private static final Map<String, String> MIME_EXTENSIONS = Map.ofEntries(
            Map.entry("application/zip", ".zip"),
            Map.entry("application/x-zip-compressed", ".zip"),
            Map.entry("application/vnd.android.package-archive", ".apk"),
            Map.entry("application/pdf", ".pdf"),
            Map.entry("application/gzip", ".gz"),
            Map.entry("application/x-gzip", ".gz"),
            Map.entry("application/x-tar", ".tar"),
            Map.entry("application/x-7z-compressed", ".7z"),
            Map.entry("application/vnd.rar", ".rar"),
            Map.entry("application/x-rar-compressed", ".rar"),
            Map.entry("application/x-xz", ".xz"),
            Map.entry("application/x-bzip2", ".bz2"),
            Map.entry("application/epub+zip", ".epub"),
            Map.entry("application/json", ".json"),
            Map.entry("text/plain", ".txt"),
            Map.entry("text/csv", ".csv"),
            Map.entry("image/jpeg", ".jpg"),
            Map.entry("image/png", ".png"),
            Map.entry("image/webp", ".webp"),
            Map.entry("image/gif", ".gif"),
            Map.entry("image/svg+xml", ".svg"),
            Map.entry("video/mp4", ".mp4"),
            Map.entry("video/webm", ".webm"),
            Map.entry("video/x-matroska", ".mkv"),
            Map.entry("audio/mpeg", ".mp3"),
            Map.entry("audio/flac", ".flac"),
            Map.entry("audio/ogg", ".ogg"),
            Map.entry("audio/mp4", ".m4a")
    );

    private DownloadRequest() { }

    public static String address(String url, String method) {
        if (!"GET".equalsIgnoreCase(method) || url == null || url.length() > 16384) return null;
        try {
            URI uri = new URI(url);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawUserInfo() != null) return null;
            int fragment = url.indexOf('#');
            return fragment < 0 ? url : url.substring(0, fragment);
        } catch (Exception invalid) { return null; }
    }

    public static String packageName(String value) {
        if (value == null || value.length() > 255 || !value.isEmpty()
                && !value.matches("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")) {
            throw new IllegalArgumentException("下载器应用包名无效");
        }
        return value;
    }

    public static String normalizeMimeType(String contentType) {
        if (contentType == null) return "";
        int semi = contentType.indexOf(';');
        String base = (semi < 0 ? contentType : contentType.substring(0, semi)).trim().toLowerCase(Locale.ROOT);
        return base.matches("[\\w.+-]+/[\\w.+-]+") ? base : "";
    }

    public static String extensionForMimeType(String contentType) {
        String mime = normalizeMimeType(contentType);
        return mime.isEmpty() ? "" : MIME_EXTENSIONS.getOrDefault(mime, "");
    }

    public static boolean hasExtension(String filename) {
        if (filename == null) return false;
        int dot = filename.lastIndexOf('.');
        return dot > 0 && filename.substring(dot).matches("\\.[A-Za-z0-9]{1,10}");
    }

    public static String appendExtension(String filename, String extension) {
        if (extension == null || !extension.matches("\\.[A-Za-z0-9]{1,10}")) return filename;
        return truncateUtf8(filename, extension);
    }

    /** Extracts the raw filename from an HTTP Content-Disposition header (RFC 6266 / RFC 5987). */
    public static String parseContentDispositionFilename(String header) {
        if (header == null || header.isEmpty()) return null;
        String extValue = null;
        String plainValue = null;
        int i = 0;
        int len = header.length();
        while (i < len) {
            while (i < len && (header.charAt(i) == ';' || Character.isWhitespace(header.charAt(i)))) i++;
            if (i >= len) break;
            int keyStart = i;
            while (i < len && header.charAt(i) != '=' && header.charAt(i) != ';') i++;
            String key = header.substring(keyStart, i).trim();
            if (i >= len || header.charAt(i) == ';') { i++; continue; }
            i++; // skip '='
            while (i < len && Character.isWhitespace(header.charAt(i))) i++;
            String value;
            if (i < len && header.charAt(i) == '"') {
                i++; // skip opening quote
                StringBuilder quoted = new StringBuilder();
                while (i < len) {
                    char c = header.charAt(i++);
                    if (c == '\\' && i < len) quoted.append(header.charAt(i++));
                    else if (c == '"') break;
                    else quoted.append(c);
                }
                value = quoted.toString();
                while (i < len && header.charAt(i) != ';') i++;
            } else {
                int valStart = i;
                while (i < len && header.charAt(i) != ';') i++;
                value = header.substring(valStart, i).trim();
            }
            if (key.equalsIgnoreCase("filename*")) {
                String decoded = decodeExtValue(value);
                if (decoded != null && !decoded.isEmpty()) extValue = decoded;
            } else if (key.equalsIgnoreCase("filename") && plainValue == null && !value.isEmpty()) {
                plainValue = decodePlainDispositionValue(value);
            }
        }
        String chosen = extValue != null ? extValue : plainValue;
        if (chosen == null || chosen.isEmpty()) return null;
        int slash = Math.max(chosen.lastIndexOf('/'), chosen.lastIndexOf('\\'));
        if (slash >= 0) chosen = chosen.substring(slash + 1);
        return chosen.isEmpty() ? null : chosen;
    }

    /** Resolves a clean, safe UTF-8 filename using Content-Disposition, redirect URL, initial URL, and MIME. */
    public static String resolveFilename(String initialUrl, String finalUrl, String contentDisposition, String contentType) {
        String name = sanitizeFilename(parseContentDispositionFilename(contentDisposition));
        if (name.isEmpty() && finalUrl != null && !finalUrl.equals(initialUrl)) {
            name = sanitizeFilename(urlPathBasename(finalUrl));
        }
        if (name.isEmpty()) {
            name = sanitizeFilename(urlPathBasename(initialUrl));
        }
        if (name.isEmpty()) name = "download";

        int dot = name.lastIndexOf('.');
        String extension = dot > 0 && name.substring(dot).matches("\\.[A-Za-z0-9]{1,10}") ? name.substring(dot) : "";
        String stem = extension.isEmpty() ? name : name.substring(0, dot);
        if (extension.isEmpty()) {
            extension = extensionForMimeType(contentType);
        }
        return truncateUtf8(stem, extension);
    }

    public static String sanitizeFilename(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder clean = new StringBuilder();
        raw.codePoints().forEach(point -> {
            if (Character.isISOControl(point) || Character.getType(point) == Character.FORMAT
                    || "/\\<>:\"|?*".indexOf(point) >= 0) clean.append('_');
            else clean.appendCodePoint(point);
        });
        return clean.toString().replaceAll("^[.\\s]+|[.\\s]+$", "");
    }

    private static String truncateUtf8(String stem, String extension) {
        String safeStem = stem == null || stem.isEmpty() ? "download" : stem;
        String safeExt = extension == null ? "" : extension;
        int budget = MAX_FILENAME_BYTES - safeExt.getBytes(StandardCharsets.UTF_8).length;
        StringBuilder shortName = new StringBuilder();
        for (int offset = 0, bytes = 0; offset < safeStem.length();) {
            int point = safeStem.codePointAt(offset);
            String next = new String(Character.toChars(point));
            int size = next.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + size > budget) break;
            shortName.append(next);
            bytes += size;
            offset += Character.charCount(point);
        }
        if (shortName.length() == 0) shortName.append("download");
        return shortName + safeExt;
    }

    /** Name hints available before handoff, without requesting the download. */
    public static String previewFilename(URI uri) {
        String query = uri.getRawQuery();
        if (query != null) {
            for (String part : query.split("&")) {
                int equals = part.indexOf('=');
                if (equals < 1) continue;
                String key = part.substring(0, equals).toLowerCase(Locale.ROOT);
                if (!key.equals("filename") && !key.equals("response-content-disposition")) continue;
                String name = percentDecode(part.substring(equals + 1), StandardCharsets.UTF_8, true);
                if (key.equals("response-content-disposition")) name = parseContentDispositionFilename(name);
                name = sanitizeFilename(name);
                if (!name.isEmpty()) return name;
            }
        }
        String name = sanitizeFilename(urlPathBasename(uri.toString()));
        if (name.equalsIgnoreCase("download") || name.equalsIgnoreCase("getfile")
                || name.toLowerCase(Locale.ROOT).matches(".*\\.(php|aspx?|jsp)")) return "";
        return name;
    }

    public static String urlPathBasename(String address) {
        if (address == null || address.isEmpty()) return "";
        try {
            String path = new URI(address).getRawPath();
            if (path == null || path.isEmpty()) return "";
            String segment = path.substring(path.lastIndexOf('/') + 1);
            if (segment.isEmpty()) return "";
            String decoded = percentDecode(segment, StandardCharsets.UTF_8, false);
            return decoded != null ? decoded : segment;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String decodeExtValue(String value) {
        if (value == null || value.isEmpty()) return null;
        int first = value.indexOf('\'');
        if (first < 0) return null;
        int second = value.indexOf('\'', first + 1);
        if (second < 0) return null;
        String charsetName = value.substring(0, first).trim();
        String encoded = value.substring(second + 1);
        Charset charset = StandardCharsets.UTF_8;
        if (!charsetName.isEmpty()) {
            try { charset = Charset.forName(charsetName); }
            catch (Exception ignored) { charset = StandardCharsets.UTF_8; }
        }
        return percentDecode(encoded, charset, false);
    }

    private static String decodePlainDispositionValue(String value) {
        boolean hasHighByte = false;
        boolean allLatin1 = true;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c > 0xFF) { allLatin1 = false; break; }
            if (c >= 0x80) hasHighByte = true;
        }
        if (allLatin1 && hasHighByte) {
            String recovered = decodeStrictUtf8(value.getBytes(StandardCharsets.ISO_8859_1));
            if (recovered != null) return recovered;
        }
        if (containsPercentEscape(value)) {
            String decoded = percentDecode(value, StandardCharsets.UTF_8, true);
            if (decoded != null) return decoded;
        }
        return value;
    }

    private static boolean containsPercentEscape(String s) {
        for (int i = 0; i + 2 < s.length(); i++) {
            if (s.charAt(i) == '%' && hexValue(s.charAt(i + 1)) >= 0 && hexValue(s.charAt(i + 2)) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static String percentDecode(String input, Charset charset, boolean strictUtf8) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '%' && i + 2 < input.length()) {
                int hi = hexValue(input.charAt(i + 1));
                int lo = hexValue(input.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            if (c <= 0x7F) {
                bytes.write(c);
            } else {
                byte[] encoded = String.valueOf(c).getBytes(charset);
                bytes.write(encoded, 0, encoded.length);
            }
        }
        byte[] raw = bytes.toByteArray();
        if (strictUtf8 && StandardCharsets.UTF_8.equals(charset)) {
            return decodeStrictUtf8(raw);
        }
        return new String(raw, charset);
    }

    private static String decodeStrictUtf8(byte[] raw) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw)).toString();
        } catch (Exception invalid) {
            return null;
        }
    }

    private static int hexValue(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return 10 + (c - 'a');
        if (c >= 'A' && c <= 'F') return 10 + (c - 'A');
        return -1;
    }
}
