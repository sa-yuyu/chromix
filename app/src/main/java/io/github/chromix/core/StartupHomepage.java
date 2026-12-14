package io.github.chromix.core;

import java.net.URI;

/** Empty means Chrome's New Tab page. Never pass non-web schemes to the launcher. */
public final class StartupHomepage {
    private StartupHomepage() {}

    public static String normalize(String input) {
        String value = input.trim();
        if (value.isEmpty()) return "";
        if (value.length() > 8192 || value.indexOf('\\') >= 0) throw invalid();
        URI url;
        try { url = URI.create(value); }
        catch (IllegalArgumentException malformed) { throw invalid(); }
        if (!("https".equalsIgnoreCase(url.getScheme()) || "http".equalsIgnoreCase(url.getScheme()))
                || url.getHost() == null || url.getRawUserInfo() != null || url.getPort() > 65535
                || url.getPort() == 0 || url.getRawAuthority().endsWith(":")) throw invalid();
        // Keep the root slash consistent with Chrome's serialized URLs.
        if (url.getRawPath().isEmpty()) {
            int end = url.getScheme().length() + 3 + url.getRawAuthority().length();
            url = URI.create(value.substring(0, end) + "/" + value.substring(end));
        }
        String encoded = url.toASCIIString();
        if (encoded.length() > 8192) throw invalid();
        return encoded;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid startup homepage");
    }
}
