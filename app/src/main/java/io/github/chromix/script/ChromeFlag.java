// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

/** A null policy key denotes a module_settings row named after the backup field. */
public enum ChromeFlag {
    DISABLE_WEB_RTC("disableWebRtc", null, false),
    DISABLE_QUIC("disableQuic", null, false),
    DOWNLOADER_ENABLED("externalDownloaderEnabled", null, false),
    CONFIRM_DOWNLOAD("confirmDownload", "ui:confirm_download", false),
    QR_SCAN("qrScan", null, false),
    KEEP_SITE_CONTROLS("keepSiteControls", null, true),
    PAGE_INFO_ENTRY("pageInfoEntry", "ui:page_info_entry", true),
    HIDE_SITE_ABOUT("hideSiteAbout", null, false),
    HIDE_SITE_HISTORY("hideSiteHistory", null, false),
    HIDE_SEARCH_HISTORY("hideSearchHistory", "ui:hide_search_history", false),
    CUSTOM_SEARCH_ENGINES("customSearchEngines", null, false),
    OMNIBOX_ENGINE_BAR("omniboxEngineBar", "ui:omnibox_engine_bar", false),
    OMNIBOX_ENGINE_DIRECT_SEARCH("omniboxEngineDirectSearch", "ui:omnibox_engine_direct_search", false),
    STARTUP_NEW_TAB("startupNewTab", "ui:startup_new_tab", false),
    KEEP_STARTUP_TABS("keepStartupTabs", "ui:keep_startup_tabs", false),
    PLUS_HOMEPAGE("plusHomepage", "ui:plus_homepage", false),
    MANUAL_NTP_SHORTCUTS_ONLY("manualNtpShortcutsOnly", "ui:manual_ntp_shortcuts_only", false),
    NTP_GRID("ntpGrid", null, false),
    APP_MENU_ENTRY("appMenuEntry", "ui:app_menu_entry", true),
    BOTTOM_ADDRESS_CUSTOM("bottomAddressCustom", null, false),
    BOTTOM_TOOLBAR_CUSTOM("bottomToolbarCustom", null, false),
    BOTTOM_TOOLBAR_TABS("bottomToolbarTabs", null, true),
    BOTTOM_TOOLBAR_MENU("bottomToolbarMenu", null, true),
    BOTTOM_ADDRESS_INPUT("bottomAddressInput", null, true),
    BOTTOM_ADDRESS_TABS("bottomAddressTabs", null, true),
    BOTTOM_ADDRESS_MENU("bottomAddressMenu", null, true),
    BOTTOM_TOOLBAR_HIDE_TOP_BACK("bottomToolbarHideTopBack", "ui:bottom_toolbar_hide_top_back", true),
    BOTTOM_TOOLBAR_HIDE_TOP_MENU("bottomToolbarHideTopMenu", "ui:bottom_toolbar_hide_top_menu", true);

    final String field;
    final String policyKey;
    final boolean defaultValue;

    ChromeFlag(String field, String policyKey, boolean defaultValue) {
        this.field = field;
        this.policyKey = policyKey;
        this.defaultValue = defaultValue;
    }
}
