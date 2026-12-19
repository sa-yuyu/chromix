package io.github.chromix.script;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** A pending MediaStore item is published only after a complete, authorized download. */
final class ScriptDownload implements AutoCloseable {
    private final ContentResolver resolver;
    private final Uri uri;
    private boolean published;
    private volatile long copyProgressNanos = System.nanoTime();
    long copyProgressNanos() { return copyProgressNanos; }
    void copyStarted() { copyProgressNanos = System.nanoTime(); }

    static void checkSize(long bytes) {
        // Blob.slice receives byte offsets as JavaScript Numbers.
        if (bytes < 0 || bytes >= (1L << 53)) throw new IllegalArgumentException("无效的本地文件大小");
    }

    static String filename(String name) {
        if (name == null || name.isBlank() || name.equals(".") || name.equals("..")
                || name.getBytes(StandardCharsets.UTF_8).length > 180
                || java.util.regex.Pattern.compile("[\\\\/\\x00-\\x1f\\x7f:*?\"<>|]").matcher(name).find()) {
            throw new IllegalArgumentException("下载名称必须是有效文件名，不能包含路径或控制字符");
        }
        return name;
    }

    ScriptDownload(Context context, String name) throws IOException {
        if (Build.VERSION.SDK_INT < 29) throw new IOException("下载需要 Android 10 或更高版本");
        resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, filename(name));
        values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("无法创建下载文件");
    }

    OutputStream open() throws IOException {
        OutputStream output = resolver.openOutputStream(uri, "w");
        if (output == null) throw new IOException("无法写入下载文件");
        return new BufferedOutputStream(output, 128 * 1024);
    }

    String publish(String mime) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.IS_PENDING, 0);
        String type = mime == null ? "application/octet-stream" : mime.split(";", 2)[0].trim();
        if (type.matches("[\\w.+-]+/[\\w.+-]+")) values.put(MediaStore.Downloads.MIME_TYPE, type);
        if (resolver.update(uri, values, null, null) != 1) throw new IOException("无法完成下载文件");
        published = true; return uri.toString();
    }

    static String mime(String value) {
        String type = value == null ? "" : value.split(";", 2)[0].trim();
        return type.matches("[\\w.+-]+/[\\w.+-]+") ? type : "application/octet-stream";
    }

    void copyTo(Uri target, ScriptNetwork.Cancellation cancel) throws IOException {
        if (!"content".equals(target.getScheme()) || uri.equals(target)) throw new IOException("无效的保存位置");
        cancel.check();
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("无法读取临时下载");
            cancel.check();
            byte[] buffer = new byte[128 * 1024];
            int first = input.read(buffer);
            cancel.check();
            try (OutputStream output = resolver.openOutputStream(target, "wt")) {
                if (output == null) throw new IOException("无法写入保存位置");
                copy(input, output, cancel, buffer, first);
            } catch (IOException | RuntimeException failure) {
                // ACTION_CREATE_DOCUMENT does not establish ownership, even for an empty URI.
                throw new IOException(java.util.Locale.getDefault().getLanguage().equals("zh")
                        ? "保存失败，目标文件可能不完整" : "Save failed; the destination file may be incomplete", failure);
            }
        }
    }

    private void copy(InputStream input, OutputStream output, ScriptNetwork.Cancellation cancel, byte[] buffer, int first) throws IOException {
        long written = 0;
        for (int size = first; size >= 0; size = input.read(buffer)) {
            if (written > Long.MAX_VALUE - size) throw new IOException("下载长度溢出");
            cancel.check(); output.write(buffer, 0, size); written += size; copyProgressNanos = System.nanoTime();
            cancel.check();
        }
        cancel.check(); output.flush(); cancel.check();
    }

    @Override public void close() {
        if (!published) try { resolver.delete(uri, null, null); } catch (Exception ignored) { }
    }
}
