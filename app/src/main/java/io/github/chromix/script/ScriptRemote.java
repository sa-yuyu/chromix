package io.github.chromix.script;


import io.github.chromix.BuildConfig;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Explicit HTTP imports and metadata checks. Downloaded text is never evaluated here. */
public final class ScriptRemote {
    public interface Fetcher { String fetch(String url) throws IOException; }
    private final Fetcher fetcher;
    public ScriptRemote() { this(ScriptRemote::fetch); }
    public ScriptRemote(Fetcher fetcher) { this.fetcher = fetcher; }

    public static final class Check {
        public final String version, downloadUrl, message;
        public Check(String version, String downloadUrl, String message) {
            this.version = version; this.downloadUrl = downloadUrl; this.message = message;
        }
        public boolean available() { return !downloadUrl.isEmpty(); }
    }

    public static String url(String value) {
        return io.github.chromix.core.RemoteUrls.httpUrl(value);
    }

    private static String one(Map<String, List<String>> metadata, String key) {
        List<String> values = metadata.get(key);
        if (values == null || values.isEmpty()) return "";
        if (values.size() != 1) throw new IllegalArgumentException("重复的 @" + key);
        return values.get(0);
    }

    record UpdateSources(String update, String download, boolean disabled) {
        String checkUrl() { return download.isEmpty() ? "" : url(update); }
    }

    static UpdateSources updateSources(UserScript installed, String origin) {
        String update = one(installed.metadata, "updateURL"), download = one(installed.metadata, "downloadURL");
        if ("none".equalsIgnoreCase(update) || "none".equalsIgnoreCase(download)) {
            return new UpdateSources("", "", true);
        }
        if (download.isEmpty()) download = origin;
        if (download.isEmpty() && update.contains(".meta.js")) download = update.replace(".meta.js", ".user.js");
        return new UpdateSources(update.isEmpty() ? download : update, download, false);
    }

    public Check check(UserScript installed, String origin) throws IOException {
        UpdateSources sources = updateSources(installed, origin);
        if (sources.disabled) return new Check("", "", "脚本已禁用在线更新");
        if (sources.download.isEmpty()) return new Check("", "", "未提供更新来源");
        if (installed.version.isEmpty()) return new Check("", "", "未声明 @version，无法比较版本");
        Map<String, List<String>> metadata = UserScript.metadata(fetcher.fetch(sources.checkUrl()));
        identity(installed, one(metadata, "name"), one(metadata, "namespace"));
        String version = one(metadata, "version");
        if (version.isEmpty()) throw new IllegalArgumentException("更新来源未声明 @version");
        return ScriptVersion.compare(version, installed.version) > 0
                ? new Check(version, url(sources.download), "可更新至 " + version)
                : new Check(version, "", "已是最新版本");
    }

    public UserScript download(String address) throws IOException { return ScriptFile.script(fetcher.fetch(url(address))); }

    public static String replacementUrl(UserScript installed, String origin) {
        UpdateSources sources = updateSources(installed, origin);
        if (sources.disabled) throw new IllegalArgumentException("脚本已禁用在线更新");
        if (sources.download.isEmpty()) throw new IllegalArgumentException("未提供更新来源，请设置 @downloadURL 或从 URL 导入");
        return url(sources.download);
    }

    /** An explicit reinstall may replace the same version; identity must still match. */
    public UserScript downloadReplacement(UserScript installed, String address) throws IOException {
        UserScript next = download(address);
        identity(installed, next.name, next.namespace);
        return next;
    }

    public UserScript downloadUpdate(UserScript installed, Check check) throws IOException {
        if (!check.available()) throw new IllegalArgumentException("没有可安装的更新");
        UserScript next = downloadReplacement(installed, check.downloadUrl);
        if (next.version.isEmpty() || ScriptVersion.compare(next.version, installed.version) <= 0
                || ScriptVersion.compare(next.version, check.version) < 0) {
            throw new IllegalArgumentException("下载版本落后于检查结果，请稍后重新检查");
        }
        return next;
    }

    private static void identity(UserScript script, String name, String namespace) {
        if (!script.name.equals(name) || !script.namespace.equals(namespace)) {
            throw new IllegalArgumentException("更新来源的名称或命名空间与已安装脚本不一致");
        }
    }

    static String fetch(String address) throws IOException {
        String target = url(address);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        for (int redirects = 0; redirects <= 5; redirects++) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
            if (System.nanoTime() > deadline) throw new IOException("下载超时");
            HttpURLConnection connection = (HttpURLConnection) URI.create(target).toURL().openConnection();
            connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(false); connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "text/javascript, application/javascript, text/plain, */*;q=0.1");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("User-Agent", "Chrome-Userscripts/" + BuildConfig.VERSION_NAME);
            // This uses Java networking, not Chrome's authenticated browsing session.
            connection.setRequestProperty("Cookie", "");
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("重定向缺少地址");
                    String next = url(URI.create(target).resolve(location).toString());
                    if ("https".equalsIgnoreCase(URI.create(target).getScheme())
                            && !"https".equalsIgnoreCase(URI.create(next).getScheme())) throw new IOException("拒绝 HTTPS 降级重定向");
                    target = next; continue;
                }
                if (status != 200) throw new IOException("服务器返回 HTTP " + status);
                if (connection.getContentLengthLong() > UserScript.MAX_BYTES) throw new IOException("脚本超过 16 MiB");
                try (InputStream input = connection.getInputStream();
                        InputStream bounded = new java.io.FilterInputStream(input) {
                            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                                if (Thread.currentThread().isInterrupted()) throw new IOException("已取消");
                                if (System.nanoTime() > deadline) throw new IOException("下载超时");
                                return super.read(buffer, offset, length);
                            }
                        }) {
                    return ScriptFile.read(bounded, UserScript.MAX_BYTES);
                }
            } finally { connection.disconnect(); }
        }
        throw new IOException("重定向次数过多");
    }
}
