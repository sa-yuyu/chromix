package io.github.chromix.core;

import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.webkit.MimeTypeMap;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;

/** Public Android download API; resolves server headers before enqueue so filenames match the response. */
public final class SystemDownloader {
    public static final int CONNECT_TIMEOUT_MS = 3500;
    public static final int READ_TIMEOUT_MS = 3500;
    public static final int MAX_REDIRECTS = 5;
    private static final String PROBE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Mobile Safari/537.36";

    public record Metadata(String finalUrl, String contentDisposition, String contentType) {
        public static Metadata empty(String address) { return new Metadata(address, null, null); }
    }

    public record Task(long id, String filename) { }

    private record ProbeAttempt(int status, String finalUrl, String contentDisposition, String contentType) { }

    private SystemDownloader() { }

    public static boolean available(Context context) {
        return context != null && context.getSystemService(DownloadManager.class) != null;
    }

    /** Skip extra HEAD/GET probes when the URL path already yields a filename with an extension. */
    public static boolean needsMetadataProbe(String address) {
        String resolved = DownloadRequest.resolveFilename(address, address, null, null);
        return !DownloadRequest.hasExtension(resolved);
    }

    public static Metadata probeMetadata(String address, String userAgent) {
        return probeMetadata(address, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, userAgent);
    }

    static Metadata probeMetadata(String address, int connectTimeoutMs, int readTimeoutMs, String userAgent) {
        String safe = DownloadRequest.address(address, "GET");
        if (safe == null) return Metadata.empty(address);
        try {
            ProbeAttempt head = probeWithMethod(safe, "HEAD", connectTimeoutMs, readTimeoutMs, userAgent);
            if (head.status >= 200 && head.status < 300) {
                return new Metadata(head.finalUrl, head.contentDisposition, head.contentType);
            }
            if (head.status == 405 || head.status == 501 || head.status == 403 || head.status == 400) {
                ProbeAttempt rangeGet = probeWithMethod(safe, "GET", connectTimeoutMs, readTimeoutMs, userAgent);
                if (rangeGet.status >= 200 && rangeGet.status < 300) {
                    return new Metadata(rangeGet.finalUrl, rangeGet.contentDisposition, rangeGet.contentType);
                }
            }
            return new Metadata(head.finalUrl, head.contentDisposition, head.contentType);
        } catch (Exception ignored) {
            return Metadata.empty(safe);
        }
    }

    private static ProbeAttempt probeWithMethod(String startUrl, String method, int connectTimeoutMs, int readTimeoutMs, String userAgent)
            throws IOException {
        String current = startUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(connectTimeoutMs);
                conn.setReadTimeout(readTimeoutMs);
                conn.setUseCaches(false);
                conn.setRequestMethod(method);
                conn.setRequestProperty("User-Agent", userAgent == null ? PROBE_USER_AGENT : userAgent);
                conn.setRequestProperty("Accept", "*/*");
                if ("GET".equals(method)) conn.setRequestProperty("Range", "bytes=0-0");
                int code = conn.getResponseCode();
                if (isRedirect(code) && hop < MAX_REDIRECTS) {
                    String location = conn.getHeaderField("Location");
                    String next = resolveRedirect(current, location);
                    if (next == null) {
                        return new ProbeAttempt(code, current,
                                conn.getHeaderField("Content-Disposition"), conn.getHeaderField("Content-Type"));
                    }
                    current = next;
                    continue;
                }
                return new ProbeAttempt(code, current,
                        conn.getHeaderField("Content-Disposition"), conn.getHeaderField("Content-Type"));
            } finally {
                conn.disconnect();
            }
        }
        return new ProbeAttempt(0, current, null, null);
    }

    private static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    private static String resolveRedirect(String baseUrl, String location) {
        if (location == null || location.isEmpty()) return null;
        try {
            URI base = new URI(baseUrl);
            String resolved = base.resolve(location.trim()).toString();
            String safe = DownloadRequest.address(resolved, "GET");
            if (safe == null) return null;
            if ("https".equalsIgnoreCase(base.getScheme()) && safe.regionMatches(true, 0, "http://", 0, 7)) {
                return null;
            }
            return safe;
        } catch (Exception invalid) {
            return null;
        }
    }

    public static Task enqueue(Context context, String address, Metadata metadata, String userAgent) {
        String safe = DownloadRequest.address(address, "GET");
        if (safe == null) throw new IllegalArgumentException("Invalid download URL");
        DownloadManager manager = context.getSystemService(DownloadManager.class);
        if (manager == null) throw new IllegalStateException("系统下载服务不可用");
        Metadata info = metadata != null ? metadata : Metadata.empty(safe);
        String name = DownloadRequest.resolveFilename(safe, info.finalUrl(), info.contentDisposition(), info.contentType());
        if (!DownloadRequest.hasExtension(name)) {
            String mime = DownloadRequest.normalizeMimeType(info.contentType());
            if (!mime.isEmpty() && !"application/octet-stream".equals(mime)
                    && !"text/html".equals(mime) && !"application/xhtml+xml".equals(mime)) {
                String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
                if (ext != null && ext.matches("[A-Za-z0-9]{1,10}")) {
                    name = DownloadRequest.appendExtension(name, "." + ext);
                }
            }
        }
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(safe));
        if (userAgent != null) request.addRequestHeader("User-Agent", userAgent);
        request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
        request.setTitle(name);
        request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        // The response determines the MIME type. Do not attach browser cookies or credentials.
        long id = manager.enqueue(request);
        if (id <= 0) throw new IllegalStateException("系统下载服务未接受任务");
        return new Task(id, name);
    }
}
