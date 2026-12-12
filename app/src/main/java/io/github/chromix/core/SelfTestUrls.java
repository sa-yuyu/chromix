// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.net.URI;

/** Shared test namespace. Only the running test server can confirm ownership. */
public final class SelfTestUrls {
    public static final String PREFIX = "/__chrome_userscripts_selftest/";

    private SelfTestUrls() {}

    public static boolean reserved(String address) {
        if (address == null) return false;
        try {
            URI uri = URI.create(address);
            return "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())
                    && uri.getRawUserInfo() == null && uri.getRawPath().startsWith(PREFIX);
        } catch (IllegalArgumentException ignored) { return false; }
    }
}
