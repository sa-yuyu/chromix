// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

/** A null policy key denotes a module_settings row named after the backup field. */
public enum ChromeFlag {
    DISABLE_WEB_RTC("disableWebRtc", null, false),
    DISABLE_QUIC("disableQuic", null, false),
    DOWNLOADER_ENABLED("externalDownloaderEnabled", null, false),
    CONFIRM_DOWNLOAD("confirmDownload", "ui:confirm_download", false),
    PAGE_INFO_ENTRY("pageInfoEntry", "ui:page_info_entry", true),
    HIDE_SEARCH_HISTORY("hideSearchHistory", "ui:hide_search_history", false),
    STARTUP_NEW_TAB("startupNewTab", "ui:startup_new_tab", false),
    KEEP_STARTUP_TABS("keepStartupTabs", "ui:keep_startup_tabs", false),
    PLUS_HOMEPAGE("plusHomepage", "ui:plus_homepage", false),
    MANUAL_NTP_SHORTCUTS_ONLY("manualNtpShortcutsOnly", "ui:manual_ntp_shortcuts_only", false),
    NTP_GRID("ntpGrid", null, false),
    APP_MENU_ENTRY("appMenuEntry", "ui:app_menu_entry", true),
    BROWSER_BRIDGE("browserBridge", null, false);

    final String field;
    final String policyKey;
    final boolean defaultValue;

    ChromeFlag(String field, String policyKey, boolean defaultValue) {
        this.field = field;
        this.policyKey = policyKey;
        this.defaultValue = defaultValue;
    }
}
