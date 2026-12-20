// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.net.URI;
import java.util.Locale;

/** Validates explicit HTTP/HTTPS URLs shared across host, script, and UI layers. */
public final class RemoteUrls {
    private RemoteUrls() { }

    private static final int MAX_DIRECT_LINK_LENGTH = 4096;
    private static final int MAX_REQUEST_URL_LENGTH = 65536;

    /** Page URLs may include a fragment, unlike explicit script and subscription links. */
    public static URI webUri(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawAuthority().endsWith(":") || uri.getPort() == 0 || uri.getPort() > 65535) return null;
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
            if (value == null || value.length() > MAX_DIRECT_LINK_LENGTH) throw new IllegalArgumentException();
            URI uri = webUri(value.trim());
            if (uri == null || uri.getRawFragment() != null) throw new IllegalArgumentException();
            return uri.toASCIIString();
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("请输入有效的 HTTP/HTTPS 脚本直链（不含账号密码或 # 片段）");
        }
    }

    /** Validates an HTTP/HTTPS request URL (XHR, download, redirect), stripping any #fragment. */
    public static String httpRequestUrl(String value) {
        try {
            if (value == null || value.length() > MAX_REQUEST_URL_LENGTH) throw new IllegalArgumentException();
            String trimmed = value.trim();
            for (int i = 0; i < trimmed.length(); i++) {
                char c = trimmed.charAt(i);
                if (c < 0x20 || c == 0x7f) throw new IllegalArgumentException();
            }
            int hash = trimmed.indexOf('#');
            String withoutFragment = hash >= 0 ? trimmed.substring(0, hash) : trimmed;
            URI uri = webUri(withoutFragment);
            if (uri == null) throw new IllegalArgumentException();
            return uri.toASCIIString();
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("请输入有效的 HTTP/HTTPS 请求地址（不含账号密码）");
        }
    }

    /** Validates an HTTP/HTTPS browser navigation URL, preserving any #fragment. */
    public static String navigationUrl(String value) {
        try {
            if (value == null || value.length() > MAX_REQUEST_URL_LENGTH) throw new IllegalArgumentException();
            URI uri = webUri(value.trim());
            if (uri == null) throw new IllegalArgumentException();
            return uri.toASCIIString();
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("请输入有效的 HTTP/HTTPS 网页地址（不含账号密码）");
        }
    }
}
