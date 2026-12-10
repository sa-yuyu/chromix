package io.github.chromix.core;

import android.content.Context;
import io.github.chromix.BuildConfig;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Third-party open-source components bundled or referenced by chromix. */
public final class OpenSourceLicenses {
    public static final String REPO_URL = "https://github.com/sa-yuyu/chromix";
    public static final String RELEASES_URL = "https://github.com/sa-yuyu/chromix/releases";

    public record Entry(String name, String author, String license, String description, String url, String assetFile) { }

    public static final List<Entry> ENTRIES = List.of(
            new Entry("Brave adblock-resources", "Brave Software 与贡献者", "MPL-2.0", "Cookie 同意提示脚本",
                    "https://github.com/brave/adblock-resources", "adblock-mpl.txt"),
            new Entry("uBlock Origin scriptlets", "Raymond Hill 与贡献者", "GPL-3.0-or-later", "页面过滤脚本",
                    "https://github.com/brave/uBlock", "brave-scriptlets-gpl.txt"),
            new Entry(
                    "Violentmonkey",
                    "Gerald",
                    "MIT",
                    "GM_* / GM.* 用户脚本运行时语义与兼容层参考",
                    "https://github.com/violentmonkey/violentmonkey",
                    "violentmonkey.txt"
            ),
            new Entry(
                    "libxposed (API & Service)",
                    "LSPosed",
                    "Apache-2.0",
                    "Xposed API 102 模块接口",
                    "https://github.com/libxposed/api",
                    null
            ),
            new Entry(
                    "sora-editor",
                    "Rosemoe",
                    "LGPL-2.1",
                    "用户脚本代码编辑器与语法高亮组件",
                    "https://github.com/Rosemoe/sora-editor",
                    null
            ),
            new Entry(
                    "OkHttp",
                    "Square",
                    "Apache-2.0",
                    "HTTP/TLS 传输、流式请求体与取消控制",
                    "https://github.com/square/okhttp",
                    "okhttp.txt"
            ),
            new Entry(
                    "Okio",
                    "Square",
                    "Apache-2.0",
                    "OkHttp 底层缓冲 I/O 支持库",
                    "https://github.com/square/okio",
                    "okio.txt"
            ),
            new Entry(
                    "Kotlin Standard Library",
                    "JetBrains",
                    "Apache-2.0",
                    "OkHttp / Okio 运行时依赖标准库",
                    "https://github.com/JetBrains/kotlin",
                    "kotlin.txt"
            ),
            new Entry(
                    "smali / dexlib2",
                    "JesusFreke",
                    "BSD-3-Clause",
                    "Chrome 安装包 DEX 静态入口定位解析",
                    "https://github.com/JesusFreke/smali",
                    "dexlib2.txt"
            ),
            new Entry(
                    "Guava",
                    "Google",
                    "Apache-2.0",
                    "dexlib2 核心集合与基础工具依赖",
                    "https://github.com/google/guava",
                    "guava.txt"
            ),
            new Entry(
                    "RE2/J",
                    "Google",
                    "BSD-3-Clause",
                    "线性时间正则表达式引擎（防回溯 DoS）",
                    "https://github.com/google/re2j",
                    null
            ),
            new Entry("adblock-rust", "Brave Software", "MPL-2.0", "网络和页面规则匹配",
                    "https://github.com/brave/adblock-rust", "adblock-mpl.txt"),
            new Entry(
                    "Mozilla Public Suffix List",
                    "Mozilla",
                    "MPL-2.0",
                    "可注册域名与站点例外后缀数据",
                    "https://github.com/publicsuffix/list",
                    "public-suffix-list.txt"
            )
    );

    private OpenSourceLicenses() { }

    public static String readLicenseText(Context context, Entry entry) {
        if (entry == null) return "";
        if (entry.assetFile() != null && !entry.assetFile().isEmpty()) {
            String assetPath = "licenses/" + entry.assetFile();
            String loaded = readFromContextAssets(context, assetPath);
            if (loaded != null && !loaded.isEmpty()) return loaded;
            loaded = readFromClassResource("/assets/" + assetPath);
            if (loaded != null && !loaded.isEmpty()) return loaded;
        }
        return entry.name() + "\n"
                + "作者 / 组织：" + entry.author() + "\n"
                + "许可证：" + entry.license() + "\n"
                + "用途：" + entry.description() + "\n"
                + "项目地址：" + entry.url();
    }

    private static String readFromContextAssets(Context context, String assetPath) {
        if (context == null) return null;
        try {
            Context source = BuildConfig.APPLICATION_ID.equals(context.getPackageName())
                    ? context
                    : context.createPackageContext(BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY);
            try (InputStream in = source.getAssets().open(assetPath)) {
                return readUtf8(in);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String readFromClassResource(String path) {
        try (InputStream in = OpenSourceLicenses.class.getResourceAsStream(path)) {
            return in == null ? null : readUtf8(in);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String readUtf8(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        return out.toString(StandardCharsets.UTF_8.name()).trim();
    }
}
