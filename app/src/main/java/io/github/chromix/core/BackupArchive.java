package io.github.chromix.core;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Fixed-name JSON sections in a ZIP; entries are never extracted to filesystem paths. */
public final class BackupArchive {
    public static final int MAX_BACKUP_BYTES = 64 * 1024 * 1024;
    public static final String MANIFEST_FILE = "manifest.json";

    public enum Part {
        USERSCRIPTS("userscripts", "用户脚本"), ADBLOCK("adblock", "广告拦截配置"), CHROME("chrome", "Chrome 设置");
        public final String key, title, file;
        Part(String key, String title) { this.key = key; this.title = title; file = key + ".json"; }
    }

    public record Contents(String legacy, Map<Part, String> sections, String manifest) {
        public Contents(String legacy, Map<Part, String> sections) {
            this(legacy, sections, null);
        }
    }

    private BackupArchive() { }

    public static byte[] write(Map<Part, String> sections) throws IOException {
        return write(sections, null);
    }

    public static byte[] write(Map<Part, String> sections, String manifestJson) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        write(bytes, sections, manifestJson);
        return bytes.toByteArray();
    }

    public static void write(OutputStream out, Map<Part, String> sections, String manifestJson) throws IOException {
        if (sections.isEmpty()) throw new IllegalArgumentException("请至少勾选一项备份内容");
        long total = 0;
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            if (manifestJson != null && !manifestJson.isEmpty()) {
                byte[] data = manifestJson.getBytes(StandardCharsets.UTF_8);
                total += data.length;
                if (total > MAX_BACKUP_BYTES) throw new IOException("备份内容超过 64 MiB");
                zip.putNextEntry(new ZipEntry(MANIFEST_FILE));
                zip.write(data);
                zip.closeEntry();
            }
            for (Part part : Part.values()) {
                if (!sections.containsKey(part)) continue;
                byte[] data = sections.get(part).getBytes(StandardCharsets.UTF_8);
                total += data.length;
                if (total > MAX_BACKUP_BYTES) throw new IOException("备份内容超过 64 MiB");
                zip.putNextEntry(new ZipEntry(part.file));
                zip.write(data);
                zip.closeEntry();
            }
        }
    }

    public static Contents read(InputStream stream) throws IOException {
        return read(stream, MAX_BACKUP_BYTES);
    }

    // The limit applies to all uncompressed entries combined, including unselected sections and manifest.
    public static Contents read(InputStream stream, int limit) throws IOException {
        if (stream == null) throw new IOException("无法读取文件");
        InputStream bounded = new LimitedInput(stream, (long) limit + 1024 * 1024, "备份文件超过大小限制");
        try (PushbackInputStream input = new PushbackInputStream(bounded, 2)) {
            byte[] header = new byte[2];
            int length = 0, next;
            while (length < header.length && (next = input.read()) != -1) header[length++] = (byte) next;
            input.unread(header, 0, length);
            if (length != 2 || header[0] != 'P' || header[1] != 'K') {
                return new Contents(readUtf8(input, limit), Map.of(), null);
            }
            Map<Part, String> sections = new EnumMap<>(Part.class);
            String manifest = null;
            char[] buffer = new char[8192];
            try (ZipInputStream zip = new ZipInputStream(input, StandardCharsets.UTF_8)) {
                LimitedInput contents = new LimitedInput(zip, limit, "备份解压内容超过大小限制");
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.isDirectory()) throw new IOException("ZIP 包含不支持的备份文件");
                    boolean isManifest = MANIFEST_FILE.equals(entry.getName());
                    Part part = null;
                    if (!isManifest) {
                        for (Part candidate : Part.values()) if (candidate.file.equals(entry.getName())) part = candidate;
                        if (part == null) throw new IOException("ZIP 包含不支持的备份文件");
                        if (sections.containsKey(part)) throw new IOException("ZIP 中存在重复的备份内容");
                    } else if (manifest != null) {
                        throw new IOException("ZIP 中存在重复的备份清单");
                    }
                    String text = decode(contents, buffer);
                    if (isManifest) manifest = text;
                    else sections.put(part, text);
                    zip.closeEntry();
                }
            }
            if (sections.isEmpty()) throw new IOException("ZIP 中没有可恢复的备份内容");
            return new Contents(null, sections, manifest);
        }
    }

    public static String exportFileName() {
        return new java.text.SimpleDateFormat("'chromix-backup-'yyyyMMdd-HHmm'.zip'", java.util.Locale.ROOT)
                .format(new java.util.Date());
    }

    /** Bounded UTF-8 input; never silently replace damaged source characters. */
    public static String readUtf8(InputStream stream, int limit) throws IOException {
        if (stream == null) throw new IOException("无法读取文件");
        return decode(new LimitedInput(stream, limit, "内容超过大小限制（" + limit / 1024 + " KiB）"), new char[8192]);
    }

    private static final class LimitedInput extends FilterInputStream {
        private long remaining;
        private final String message;
        LimitedInput(InputStream stream, long limit, String message) {
            super(stream);
            remaining = limit;
            this.message = message;
        }
        @Override public int read(byte[] bytes, int off, int len) throws IOException {
            int count = in.read(bytes, off, (int) Math.min(len, remaining + 1));
            if (count > 0 && (remaining -= count) < 0) throw new IOException(message);
            return count;
        }
        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0 && --remaining < 0) throw new IOException(message);
            return value;
        }
    }

    private static String decode(InputStream input, char[] buffer) throws IOException {
        // A fresh decoder must see EOF at the entry boundary. The caller owns the ZIP stream.
        InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder());
        StringBuilder text = new StringBuilder();
        try {
            int count;
            while ((count = reader.read(buffer)) != -1) text.append(buffer, 0, count);
        }
        catch (CharacterCodingException failure) { throw new IOException("文件不是有效的 UTF-8 文本，请转换编码后重试", failure); }
        String source = text.toString();
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        if (source.trim().isEmpty()) throw new IOException("文件为空，请选择 .user.js 脚本或 JSON 备份");
        return source;
    }
}
