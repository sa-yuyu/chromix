// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.R;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.SearchEnginePolicy.Engine;
import io.github.chromix.ui.ChromeSearchEngineHooks.IconPlan;
import io.github.chromix.ui.ChromeSearchEngineHooks.SiteSearchInfo;
import io.github.chromix.ui.ChromeSearchEngineHooks.StatusIconChoice;
import io.github.chromix.ui.SiteSearchDialogHooks.ValidationError;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public final class OmniboxEngineDropdownTest {
    @Test public void synchronousIconUpdatesDoNotSuppressLaterOrOtherWindowChanges() throws Exception {
        var updates = new ChromeSearchEngineHooks.StatusUpdates();
        var first = new HookInstaller.Call(new Object(), new Object[0]);
        var second = new HookInstaller.Call(new Object(), new Object[0]);
        assertFalse(updates.includes(first.thisObject));
        updates.begin(first);
        assertTrue(updates.includes(first.thisObject));
        assertFalse(updates.includes(second.thisObject));
        updates.begin(second);
        assertTrue(updates.includes(second.thisObject));
        second.cleanup.run();
        assertTrue(updates.includes(first.thisObject));
        first.cleanup.run();
        assertFalse(updates.includes(first.thisObject));
    }

    public static final class RecordingBinder {
        final java.util.ArrayList<Object> frames = new java.util.ArrayList<>();
        public void bind(Object model, Object view, Object key) {
            frames.add(((Object[]) model)[0]);
        }
    }

    @Test public void tabletFocusBindsOnlyTheFinalEngineWithoutAnIntermediatePlus() throws Exception {
        Object[] model = {"plus"};
        Object iconKey = new Object();
        RecordingBinder binder = new RecordingBinder();
        var method = RecordingBinder.class.getMethod("bind", Object.class, Object.class, Object.class);
        var update = new ChromeSearchEngineHooks.IconUpdate(model);
        var bind = new HookInstaller.Call(binder, new Object[]{model, new Object(), iconKey});
        assertFalse(update.defer(bind, new Object()));
        assertFalse(update.defer(new HookInstaller.Call(binder, new Object[]{new Object(), null, iconKey}), iconKey));
        update.finish(method);
        assertTrue(binder.frames.isEmpty());
        assertTrue(update.defer(bind, iconKey));
        model[0] = "engine";
        assertTrue(update.defer(bind, iconKey));
        assertTrue(binder.frames.isEmpty());
        update.finish(method);
        assertEquals(List.of("engine"), binder.frames);

        // Without a replacement, the host must still render its own icon.
        var fallback = new ChromeSearchEngineHooks.IconUpdate(model);
        model[0] = "host";
        assertTrue(fallback.defer(bind, iconKey));
        fallback.finish(method);
        assertEquals(List.of("engine", "host"), binder.frames);
    }

    @Test public void idleChoiceIsBoundToTheOriginalTab() {
        Object tab = new Object();
        Engine alternate = new Engine("one", "One", false, false, true, null);
        var choice = new NewTabAddressBar.Selection(new WeakReference<>(tab), new WeakReference<>(null), "one");
        assertSame(alternate, choice.match(tab, List.of(alternate)));
        assertNull(choice.match(new Object(), List.of(alternate)));
        choice.tab().clear();
        assertNull(choice.match(tab, List.of(alternate)));
        assertNull(choice.match(null, List.of(alternate)));
    }

    @Test public void idleChoiceResolvesAgainstLiveEnginesAndSkipsTheDefault() {
        Object tab = new Object();
        var choice = new NewTabAddressBar.Selection(new WeakReference<>(tab), new WeakReference<>(null), "one");
        Engine other = new Engine("two", "Two", false, false, true, null);
        Engine nowDefault = new Engine("one", "One", true, false, true, null);
        assertNull(choice.match(tab, List.of(other)));
        assertNull(choice.match(tab, List.of(other, nowDefault)));
        assertNull(choice.match(tab, List.of()));
    }

    @Test public void hidesWhenDisabledInactiveSingleEngineOrHubSearch() {
        assertTrue(OmniboxEngineDropdown.shouldShow(true, true, 7, 3, true));
        assertFalse(OmniboxEngineDropdown.shouldShow(false, true, 7, 3, true));
        assertFalse(OmniboxEngineDropdown.shouldShow(true, false, 7, 3, true));
        assertFalse(OmniboxEngineDropdown.shouldShow(true, true, 7, 1, true));
        assertFalse(OmniboxEngineDropdown.shouldShow(true, true, 7, 0, true));
        assertFalse(OmniboxEngineDropdown.shouldShow(true, true, 7, 3, false));
        assertFalse(OmniboxEngineDropdown.shouldShow(true, true, 29, 3, true));
        assertFalse(OmniboxEngineDropdown.shouldShow(true, true, 40, 3, true));
    }

    @Test public void distinguishesSearchQueriesFromUrls() {
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("https://github.com/foo"));
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("http://example.com"));
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("chrome://settings"));
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("javascript:void(0)"));
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("view-source:https://a.com"));
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("github.com/openai"));
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("localhost"));
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("localhost:3000"));
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("127.0.0.1:8080/api"));
        assertTrue(OmniboxEngineDropdown.looksLikeUrl("example.com:8080/foo"));
        assertFalse(OmniboxEngineDropdown.looksLikeUrl("127.0"));
        assertFalse(OmniboxEngineDropdown.looksLikeUrl("foo:bar"));
        assertFalse(OmniboxEngineDropdown.looksLikeUrl("天气"));
        assertFalse(OmniboxEngineDropdown.looksLikeUrl("android hook"));
        assertFalse(OmniboxEngineDropdown.looksLikeUrl("中文搜索"));
        assertFalse(OmniboxEngineDropdown.looksLikeUrl("foo.bar baz"));
        assertFalse(OmniboxEngineDropdown.looksLikeUrl("   "));
    }

    @Test public void guardsTemporaryEngineInterceptionAndStripsPrefix() {
        assertFalse(ChromeSearchEngineHooks.shouldInterceptTempQuery("", "baidu.com"));
        assertFalse(ChromeSearchEngineHooks.shouldInterceptTempQuery("   ", "baidu.com"));
        assertFalse(ChromeSearchEngineHooks.shouldInterceptTempQuery("example.com", "baidu.com"));
        assertFalse(ChromeSearchEngineHooks.shouldInterceptTempQuery("localhost:3000", "baidu.com"));
        assertFalse(ChromeSearchEngineHooks.shouldInterceptTempQuery("baidu.com weather", "baidu.com"));
        assertFalse(ChromeSearchEngineHooks.shouldInterceptTempQuery("weather", ""));
        assertTrue(ChromeSearchEngineHooks.shouldInterceptTempQuery("weather", "baidu.com"));
        assertTrue(ChromeSearchEngineHooks.shouldInterceptTempQuery("天气预报", "baidu.com"));

        assertEquals("天气预报", ChromeSearchEngineHooks.stripKeywordPrefix("baidu.com 天气预报", "baidu.com"));
        assertEquals("", ChromeSearchEngineHooks.stripKeywordPrefix("baidu.com ", "baidu.com"));
        assertEquals("bing.com 天气", ChromeSearchEngineHooks.stripKeywordPrefix("bing.com 天气", "baidu.com"));
        assertEquals("baidu.com", ChromeSearchEngineHooks.stripKeywordPrefix("baidu.com", "baidu.com"));
        assertEquals("baidu.com 天气", ChromeSearchEngineHooks.stripKeywordPrefix("baidu.com 天气", ""));
        assertNull(ChromeSearchEngineHooks.stripKeywordPrefix(null, "baidu.com"));
    }

    @Test public void extractsSafeMonogram() {
        assertEquals("G", OmniboxEngineDropdown.monogram("github"));
        assertEquals("百", OmniboxEngineDropdown.monogram(" 百度 "));
        assertEquals("?", OmniboxEngineDropdown.monogram(""));
        assertEquals("?", OmniboxEngineDropdown.monogram(null));
    }

    @Test public void compactMenuUsesMeasuredRowsAndLeavesTheEditorClear() {
        assertTrue(OmniboxEngineDropdown.needsHorizontalList(204, 157, 156, 156));
        assertTrue(OmniboxEngineDropdown.needsHorizontalList(468, 157, 156, 156));
        assertFalse(OmniboxEngineDropdown.needsHorizontalList(469, 157, 156, 156));
        assertTrue(OmniboxEngineDropdown.needsHorizontalList(469, 157, 156, 180));
        assertFalse(OmniboxEngineDropdown.needsHorizontalList(313, 157, 156, 0));
        int top = OmniboxEngineDropdown.resolvePopupY(395, 577, 152, 577, 156, 13);
        assertTrue(top >= 152);
        assertEquals(395 - 13, top + 156);
    }

    @Test public void clampsPopupWidthToBounds() {
        assertEquals(624, OmniboxEngineDropdown.resolvePopupWidth(300, 624, 780, 1080, 48));
        assertEquals(700, OmniboxEngineDropdown.resolvePopupWidth(700, 624, 780, 1080, 48));
        assertEquals(780, OmniboxEngineDropdown.resolvePopupWidth(950, 624, 780, 1080, 48));
        assertEquals(624, OmniboxEngineDropdown.resolvePopupWidth(750, 624, 780, 680, 48));
        assertEquals(680, OmniboxEngineDropdown.resolvePopupWidth(750, 600, 780, 776, 48));
    }

    @Test public void validatesAddSearchEngineInputs() {
        Set<String> existing = Set.of("google.com", "baidu.com");
        assertEquals(ValidationError.NONE, SiteSearchDialogHooks.validateInput(
                "DuckDuckGo", "ddg", "https://duckduckgo.com/?q=%s", existing));
        assertEquals(ValidationError.NONE, SiteSearchDialogHooks.validateInput(
                "Wikipedia", "wk", "https://en.wikipedia.org/wiki/Special:Search?search={searchTerms}", existing));
        assertEquals(ValidationError.NAME_REQUIRED, SiteSearchDialogHooks.validateInput(
                "   ", "ddg", "https://duckduckgo.com/?q=%s", existing));
        assertEquals(ValidationError.KEYWORD_INVALID, SiteSearchDialogHooks.validateInput(
                "Tabs", "@tabs", "https://example.com/?q=%s", existing));
        assertEquals(ValidationError.KEYWORD_INVALID, SiteSearchDialogHooks.validateInput(
                "Bad", "a b", "https://example.com/?q=%s", existing));
        assertEquals(ValidationError.KEYWORD_EXISTS, SiteSearchDialogHooks.validateInput(
                "Google Dup", "google.com", "https://google.com/search?q=%s", existing));
        assertEquals(ValidationError.URL_INVALID, SiteSearchDialogHooks.validateInput(
                "Bad", "bd", "ftp://example.com/?q=%s", existing));
        assertEquals(ValidationError.URL_INVALID, SiteSearchDialogHooks.validateInput(
                "Bad", "bd", "https://example.com/search", existing));
    }

    @Test public void positionsPopupBelowTopToolbarAboveBottomToolbarAndClamps() {
        // Top toolbar: plenty of room below anchor.
        assertEquals(216, OmniboxEngineDropdown.resolvePopupY(100, 200, 80, 1400, 420, 16));
        // Bottom toolbar: plenty of room above anchor.
        assertEquals(964, OmniboxEngineDropdown.resolvePopupY(1400, 1500, 80, 1600, 420, 16));
        // Cramped screen: picks larger side and clamps inside visible top/bottom bounds.
        assertEquals(96, OmniboxEngineDropdown.resolvePopupY(260, 360, 80, 500, 420, 16));
        // Horizontal LTR alignment and right-edge clamping.
        assertEquals(36, OmniboxEngineDropdown.resolvePopupX(36, 136, 0, 1080, 660, 24, false));
        assertEquals(396, OmniboxEngineDropdown.resolvePopupX(900, 1000, 0, 1080, 660, 24, false));
        // Horizontal RTL alignment and left-edge clamping.
        assertEquals(340, OmniboxEngineDropdown.resolvePopupX(900, 1000, 0, 1080, 660, 24, true));
        assertEquals(24, OmniboxEngineDropdown.resolvePopupX(40, 140, 0, 1080, 660, 24, true));
    }

    @Test public void resolvesSearchEngineSettingsTitleAndSummary() {
        assertEquals(R.string.custom_search_engines,
                ChromeSettingsPages.titleResource("search_engine_settings", false));
        java.util.function.IntFunction<String> idStr = String::valueOf;
        assertEquals("", ChromeSettingsPage.customSearchEnginesSummary(idStr, false, false));
        assertEquals("", ChromeSettingsPage.customSearchEnginesSummary(idStr, false, true));
        assertEquals(String.valueOf(R.string.restart_chrome_to_apply),
                ChromeSettingsPage.customSearchEnginesSummary(idStr, true, false));
        assertEquals("", ChromeSettingsPage.customSearchEnginesSummary(idStr, true, true));
    }

    @Test public void plansStatusIconForSiteSearchStarterPacksAndTempEngines() {
        Engine google = new Engine("google.com", "Google", true, true, false, null);
        Engine baidu = new Engine("baidu.com", "百度", false, true, false, null);
        Engine bing = new Engine("bing.com", "Bing", false, true, false, null);
        List<Engine> engines = List.of(google, baidu, bing);

        // 1. Starter Packs (@gemini, @history, and '@'-prefixed custom with starterPackId=0):
        // always trust non-null native site icon; never fall back to default engine when absent.
        SiteSearchInfo gemini = new SiteSearchInfo("@gemini", "Gemini", 4);
        assertEquals(StatusIconChoice.USE_NATIVE_SITE_ICON,
                ChromeSearchEngineHooks.planStatusIcon(gemini, true, bing, google, engines).choice());
        assertEquals(StatusIconChoice.KEEP_HOST_ICON,
                ChromeSearchEngineHooks.planStatusIcon(gemini, false, bing, google, engines).choice());

        SiteSearchInfo history = new SiteSearchInfo("@历史记录", "历史记录", 2);
        assertEquals(StatusIconChoice.USE_NATIVE_SITE_ICON,
                ChromeSearchEngineHooks.planStatusIcon(history, true, null, google, engines).choice());
        assertEquals(StatusIconChoice.KEEP_HOST_ICON,
                ChromeSearchEngineHooks.planStatusIcon(history, false, null, google, engines).choice());

        SiteSearchInfo atCustom = new SiteSearchInfo("@custom", "Custom", 0);
        assertEquals(StatusIconChoice.KEEP_HOST_ICON,
                ChromeSearchEngineHooks.planStatusIcon(atCustom, false, null, google, engines).choice());

        // 2. Unlisted / Category-2 auto-discovered site search:
        // trust native site icon when available, otherwise draw monogram from fullName/keyword.
        SiteSearchInfo douban = new SiteSearchInfo("douban.com", "豆瓣(手机版)", 0);
        assertEquals(StatusIconChoice.USE_NATIVE_SITE_ICON,
                ChromeSearchEngineHooks.planStatusIcon(douban, true, bing, google, engines).choice());
        IconPlan doubanMono = ChromeSearchEngineHooks.planStatusIcon(douban, false, bing, google, engines);
        assertEquals(StatusIconChoice.SITE_MONOGRAM, doubanMono.choice());
        assertEquals("豆瓣(手机版)", doubanMono.monogramLabel());
        assertEquals("douban.com", doubanMono.cacheKeyword());

        SiteSearchInfo blankName = new SiteSearchInfo("example.org", "  ", 0);
        IconPlan blankMono = ChromeSearchEngineHooks.planStatusIcon(blankName, false, null, google, engines);
        assertEquals(StatusIconChoice.SITE_MONOGRAM, blankMono.choice());
        assertEquals("example.org", blankMono.monogramLabel());

        // 3. Listed website search (exact and case-insensitive keyword matching):
        SiteSearchInfo baiduSite = new SiteSearchInfo("baidu.com", "百度", 0);
        assertEquals(StatusIconChoice.USE_NATIVE_SITE_ICON,
                ChromeSearchEngineHooks.planStatusIcon(baiduSite, true, bing, google, engines).choice());
        IconPlan baiduPlan = ChromeSearchEngineHooks.planStatusIcon(baiduSite, false, bing, google, engines);
        assertEquals(StatusIconChoice.RESOLVE_ENGINE, baiduPlan.choice());
        assertSame(baidu, baiduPlan.engine());

        SiteSearchInfo baiduUpper = new SiteSearchInfo("BAIDU.COM", "百度", 0);
        IconPlan baiduUpperPlan = ChromeSearchEngineHooks.planStatusIcon(baiduUpper, false, null, google, engines);
        assertEquals(StatusIconChoice.RESOLVE_ENGINE, baiduUpperPlan.choice());
        assertSame(baidu, baiduUpperPlan.engine());
        assertNull(ChromeSearchEngineHooks.findEngineByKeyword(engines, ""));
        assertNull(ChromeSearchEngineHooks.findEngineByKeyword(engines, "unknown.test"));

        // 4. Normal / temporary default-search mode (site == null):
        IconPlan tempPlan = ChromeSearchEngineHooks.planStatusIcon(null, false, bing, google, engines);
        assertEquals(StatusIconChoice.RESOLVE_ENGINE, tempPlan.choice());
        assertSame(bing, tempPlan.engine());

        IconPlan defaultPlan = ChromeSearchEngineHooks.planStatusIcon(null, false, null, google, engines);
        assertEquals(StatusIconChoice.RESOLVE_ENGINE, defaultPlan.choice());
        assertSame(google, defaultPlan.engine());

        assertEquals(StatusIconChoice.KEEP_HOST_ICON,
                ChromeSearchEngineHooks.planStatusIcon(null, false, null, null, engines).choice());
    }
}
