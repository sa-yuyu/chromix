// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.net.URI;
import java.util.Locale;

/** Validates explicit HTTP/HTTPS URLs shared across host, script, and UI layers. */
public final class RemoteUrls {
    private RemoteUrls() { }

    /** Page URLs may include a fragment, unlike explicit script and subscription links. */
    public static URI webUri(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getRawUserInfo() != null) return null;
            return uri;
        } catch (IllegalArgumentException | NullPointerException ignored) { return null; }
    }

    public static String site(String url) {
        URI uri = webUri(url);
        return uri == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
    }

    public static boolean sameOrigin(String first, String second) {
        URI a = webUri(first), b = webUri(second);
        if (a == null || b == null) return false;
        int aPort = a.getPort() == -1 ? (a.getScheme().equalsIgnoreCase("https") ? 443 : 80) : a.getPort();
        int bPort = b.getPort() == -1 ? (b.getScheme().equalsIgnoreCase("https") ? 443 : 80) : b.getPort();
        return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost()) && aPort == bPort;
    }

    public static String httpUrl(String value) {
        try {
            if (value == null || value.length() > 4096) throw new IllegalArgumentException();
            URI uri = URI.create(value.trim());
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getPort() > 65535 || uri.getPort() == 0) throw new IllegalArgumentException();
            return uri.toASCIIString();
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("请输入有效的 HTTP/HTTPS 脚本直链（不含账号密码或 # 片段）");
        }
    }
}
