package io.github.chromix.core;

import android.content.res.Resources;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Third-party open-source components bundled or referenced by chromix. */
public final class OpenSourceLicenses {
    public static final String REPO_URL = "https://github.com/sa-yuyu/chromix";
    public static final String RELEASES_URL = "https://github.com/sa-yuyu/chromix/releases";

    public record Entry(String name, String author, String license, int description, String url, String assetFile) {
        public String author(Resources strings) {
            return name.equals("Brave adblock-resources") || name.equals("uBlock Origin scriptlets")
                    ? strings.getString(io.github.chromix.R.string.contributors, author) : author;
        }
    }

    public static final List<Entry> ENTRIES = List.of(
            new Entry("AndroidX CameraX & Activity", "Android Open Source Project", "Apache-2.0",
                    io.github.chromix.R.string.license_camera, "https://developer.android.com/jetpack/androidx", "apache-2.0.txt"),
            new Entry("ZXing Core", "ZXing authors", "Apache-2.0",
                    io.github.chromix.R.string.license_zxing, "https://github.com/zxing/zxing", "apache-2.0.txt"),
            new Entry("Brave adblock-resources", "Brave Software", "MPL-2.0", io.github.chromix.R.string.license_brave_adblock_resources,
                    "https://github.com/brave/adblock-resources", "adblock-mpl.txt"),
            new Entry("uBlock Origin scriptlets", "Raymond Hill", "GPL-3.0-or-later", io.github.chromix.R.string.license_ublock_origin_scriptlets,
                    "https://github.com/brave/uBlock", "brave-scriptlets-gpl.txt"),
            new Entry(
                    "Violentmonkey",
                    "Gerald",
                    "MIT",
                    io.github.chromix.R.string.license_violentmonkey,
                    "https://github.com/violentmonkey/violentmonkey",
                    "violentmonkey.txt"
            ),
            new Entry(
                    "libxposed (API & Service)",
                    "LSPosed",
                    "Apache-2.0",
                    io.github.chromix.R.string.license_libxposed_api_service,
                    "https://github.com/libxposed/service",
                    "libxposed-service.txt"
            ),
            new Entry(
                    "sora-editor",
                    "Rosemoe",
                    "LGPL-2.1",
                    io.github.chromix.R.string.license_sora_editor,
                    "https://github.com/Rosemoe/sora-editor",
                    "sora-editor.txt"
            ),
            new Entry(
                    "OkHttp",
                    "Square",
                    "Apache-2.0",
                    io.github.chromix.R.string.license_okhttp,
                    "https://github.com/square/okhttp",
                    "okhttp.txt"
            ),
            new Entry(
                    "Okio",
                    "Square",
                    "Apache-2.0",
                    io.github.chromix.R.string.license_okio,
                    "https://github.com/square/okio",
                    "okio.txt"
            ),
            new Entry(
                    "Kotlin Standard Library",
                    "JetBrains",
                    "Apache-2.0",
                    io.github.chromix.R.string.license_kotlin_standard_library,
                    "https://github.com/JetBrains/kotlin",
                    "kotlin.txt"
            ),
            new Entry(
                    "smali / dexlib2",
                    "JesusFreke",
                    "BSD-3-Clause",
                    io.github.chromix.R.string.license_smali_dexlib2,
                    "https://github.com/JesusFreke/smali",
                    "dexlib2.txt"
            ),
            new Entry(
                    "Guava",
                    "Google",
                    "Apache-2.0",
                    io.github.chromix.R.string.license_guava,
                    "https://github.com/google/guava",
                    "guava.txt"
            ),
            new Entry(
                    "RE2/J",
                    "Google",
                    "BSD-3-Clause",
                    io.github.chromix.R.string.license_re2_j,
                    "https://github.com/google/re2j",
                    "re2j.txt"
            ),
            new Entry("adblock-rust", "Brave Software", "MPL-2.0", io.github.chromix.R.string.license_adblock_rust,
                    "https://github.com/brave/adblock-rust", "adblock-mpl.txt"),
            new Entry(
                    "Mozilla Public Suffix List",
                    "Mozilla",
                    "MPL-2.0",
                    io.github.chromix.R.string.license_mozilla_public_suffix_list,
                    "https://github.com/publicsuffix/list",
                    "public-suffix-list.txt"
            )
    );

    private OpenSourceLicenses() { }

    public static String readLicenseText(Resources strings, Entry entry) {
        if (entry == null) return "";
        if (entry.assetFile() != null && !entry.assetFile().isEmpty()) {
            String assetPath = "licenses/" + entry.assetFile();
            String loaded = readFromAssets(strings, assetPath);
            if (loaded != null && !loaded.isEmpty()) return loaded;
            loaded = readFromClassResource("/assets/" + assetPath);
            if (loaded != null && !loaded.isEmpty()) return loaded;
        }
        return entry.name() + "\n"
                + strings.getString(io.github.chromix.R.string.license_meta, entry.author(strings), entry.license(),
                        strings.getString(entry.description()), entry.url());
    }

    private static String readFromAssets(Resources resources, String assetPath) {
        try (InputStream in = resources.getAssets().open(assetPath)) {
            return readUtf8(in);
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
