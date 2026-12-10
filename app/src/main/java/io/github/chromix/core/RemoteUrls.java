// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.net.URI;

/** Validates explicit HTTP/HTTPS URLs shared across host, script, and UI layers. */
public final class RemoteUrls {
    private RemoteUrls() { }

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
