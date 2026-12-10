package io.github.chromix.core;

public final class ChromixPolicy {
    public static final String PACKAGE = "com.android.chrome";
    public static final java.util.List<String> BROWSERS = java.util.List.of(PACKAGE, "com.chrome.beta", "com.chrome.dev");
    public static boolean isBrowser(String name) { return name != null && BROWSERS.contains(name); }
    public static final String TESTED_VERSION = "158.0.8127.107";
    public static final String LOG_TAG = "Chromix";
    private ChromixPolicy() { }
}
