// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static org.junit.Assert.*;
import io.github.chromix.ui.TabSheetPosition.Mode;
import java.util.Locale;
import org.junit.Test;

public final class TabSheetPositionTest {
    @Test public void swipesFollowVisualOrderWithoutWrapping() {
        assertEquals(Mode.PRIVATE, Mode.REGULAR.adjacent(1, false));
        assertEquals(Mode.REGULAR, Mode.PRIVATE.adjacent(-1, false));
        assertEquals(Mode.REGULAR, Mode.REGULAR.adjacent(-1, false));
        assertEquals(Mode.PRIVATE, Mode.PRIVATE.adjacent(1, false));
        for (Mode mode : Mode.values()) {
            assertEquals(mode, mode.adjacent(0, false));
            assertEquals(mode.adjacent(-1, false), mode.adjacent(1, true));
            assertEquals(mode.adjacent(1, false), mode.adjacent(-1, true));
        }
    }

    @Test public void segmentOrderAndInitialLocation() {
        assertArrayEquals(new Mode[]{Mode.REGULAR, Mode.PRIVATE}, Mode.values());
        assertEquals(Mode.REGULAR, Mode.initial(false, null));
        assertEquals(Mode.REGULAR, Mode.initial(false, new Object()));
        assertEquals(Mode.PRIVATE, Mode.initial(true, new Object()));
        assertEquals(Mode.PRIVATE, Mode.initial(true));
        assertEquals(Mode.REGULAR, Mode.initial(false));
    }

    @Test public void cardSurfaceTintAndFilterMatchHelpers() {
        int baseLight = 0xFFF0F4F9;
        assertEquals(baseLight, TabSheet.cardSurfaceTint(0, baseLight, false, false));
        int lightTint = TabSheet.cardSurfaceTint(0xFF0B57D0, baseLight, false, false);
        assertNotEquals(baseLight, lightTint);
        int baseDark = 0xFF1E1F20;
        int darkTint = TabSheet.cardSurfaceTint(0xFF0B57D0, baseDark, true, false);
        int incTint = TabSheet.cardSurfaceTint(0xFF0B57D0, baseDark, true, true);
        assertNotEquals(baseDark, darkTint);
        assertNotEquals(darkTint, incTint);

        assertTrue(TabSheet.filterMatches("", "GitHub", "github.com"));
        assertTrue(TabSheet.filterMatches("  ", "GitHub", "github.com"));
        assertTrue(TabSheet.filterMatches("git", "Chromix", "github.com"));
        assertTrue(TabSheet.filterMatches("CHROMIX", "sa-yuyu/chromix", "example.test"));
        assertFalse(TabSheet.filterMatches("youtube", "sa-yuyu/chromix", "github.com"));
    }

    @Test public void compactCountFormatsChineseAndEnglishLocales() {
        assertEquals("—", BottomMenuContent.formatCompactCount(-1, Locale.ENGLISH));
        assertEquals("0", BottomMenuContent.formatCompactCount(0, Locale.ENGLISH));
        assertEquals("42", BottomMenuContent.formatCompactCount(42, Locale.SIMPLIFIED_CHINESE));
        assertEquals("999", BottomMenuContent.formatCompactCount(999, Locale.ENGLISH));
        assertEquals("1.5K", BottomMenuContent.formatCompactCount(1_500, Locale.ENGLISH));
        assertEquals("120K", BottomMenuContent.formatCompactCount(120_000, Locale.ENGLISH));
        assertEquals("1.2M", BottomMenuContent.formatCompactCount(1_200_000, Locale.ENGLISH));
        assertEquals("8500", BottomMenuContent.formatCompactCount(8_500, Locale.SIMPLIFIED_CHINESE));
        assertEquals("1.2万", BottomMenuContent.formatCompactCount(12_000, Locale.SIMPLIFIED_CHINESE));
        assertEquals("12万", BottomMenuContent.formatCompactCount(120_000, Locale.SIMPLIFIED_CHINESE));
        assertEquals("1.5亿", BottomMenuContent.formatCompactCount(150_000_000, Locale.SIMPLIFIED_CHINESE));
    }

    @Test public void paletteEnsuresHighContrastOnSecondaryContainer() {
        int lightBg = 0xFFD3E0FD;
        int washedOut = 0xFF57637B;
        int preferredDark = 0xFF111C2E;
        assertTrue(UiPalette.contrastRatio(washedOut, lightBg) < 7.0);
        assertTrue(UiPalette.contrastRatio(preferredDark, lightBg) >= 7.0);
        assertEquals(preferredDark, UiPalette.ensureContrast(washedOut, lightBg, preferredDark, 0xFF000000, 7.0));
        assertEquals(0xFF000000, UiPalette.ensureContrast(washedOut, lightBg, 0xFF607080, 0xFF000000, 7.0));
        assertEquals(0xFF000000, UiPalette.ensureContrast(washedOut, lightBg, null, 0xFF000000, 7.0));

        int darkBg = 0xFF394457;
        int darkFg = 0xFFD3E3FD;
        assertTrue(UiPalette.contrastRatio(darkFg, darkBg) >= 7.0);
        assertEquals(darkFg, UiPalette.ensureContrast(darkFg, darkBg, 0xFFFFFFFF, 0xFFFFFFFF, 7.0));
    }
}
