package io.github.chromix.ui;


import io.github.chromix.host.ChromeHostResolver;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Color;

/** A snapshot of host colors, separate from the framework theme used to create widgets. */
final class UiPalette {
    static final int INCOGNITO_SURFACE = 0xFF131314;
    static final int INCOGNITO_SURFACE_CONTAINER_LOW = 0xFF1B1B1B;
    static final int INCOGNITO_SURFACE_CONTAINER = 0xFF1E1F20;
    static final int INCOGNITO_SURFACE_CONTAINER_HIGH = 0xFF282A2C;
    static final int INCOGNITO_SURFACE_CONTAINER_HIGHEST = 0xFF333537;
    static final int INCOGNITO_SURFACE_BRIGHT = 0xFF37393B;
    static final int INCOGNITO_TEXT = 0xFFE8EAED;
    static final int INCOGNITO_SECONDARY_TEXT = 0xFF9AA0A6;
    static final int INCOGNITO_PRIMARY = 0xFFA8C7FA;
    static final int INCOGNITO_ON_PRIMARY = 0xFF062E6F;
    static final int INCOGNITO_PRIMARY_CONTAINER = 0xFF0842A0;
    static final int INCOGNITO_SECONDARY_CONTAINER = 0xFF394457;
    static final int INCOGNITO_ON_SECONDARY_CONTAINER = 0xFFD3E3FD;
    static final int INCOGNITO_OUTLINE = 0xFF8E918F;
    static final int INCOGNITO_OUTLINE_VARIANT = 0xFF444746;

    private static volatile UiPalette incognitoInstance;

    final boolean dark, incognito;
    final int text, secondaryText, primary, onPrimary, surface, surfaceContainer, surfaceContainerLow, group, panel, dialogSurface, surfaceHighest, outline, outlineVariant, divider;
    final int inverseSurface, inverseOnSurface, inversePrimary;
    final int secondaryContainer, onSecondaryContainer;
    final int error, onError, errorContainer, onErrorContainer;
    final int disabledContainer, disabledContent;
    final int warning, warningContainer;
    final int success, successContainer;
    final ColorStateList switchThumb, switchTrack, switchOutline;

    static UiPalette incognito() {
        UiPalette cached = incognitoInstance;
        if (cached == null) {
            cached = new UiPalette();
            incognitoInstance = cached;
        }
        return cached;
    }

    private UiPalette() {
        dark = true;
        incognito = true;
        panel = INCOGNITO_SURFACE;
        surfaceContainerLow = INCOGNITO_SURFACE_CONTAINER_LOW;
        surfaceContainer = INCOGNITO_SURFACE_CONTAINER;
        surface = INCOGNITO_SURFACE_CONTAINER_HIGH;
        dialogSurface = INCOGNITO_SURFACE_CONTAINER_HIGH;
        surfaceHighest = INCOGNITO_SURFACE_CONTAINER_HIGHEST;
        group = INCOGNITO_SURFACE_BRIGHT;
        text = INCOGNITO_TEXT;
        secondaryText = INCOGNITO_SECONDARY_TEXT;
        primary = INCOGNITO_PRIMARY;
        onPrimary = INCOGNITO_ON_PRIMARY;
        secondaryContainer = INCOGNITO_SECONDARY_CONTAINER;
        onSecondaryContainer = INCOGNITO_ON_SECONDARY_CONTAINER;
        outline = INCOGNITO_OUTLINE;
        outlineVariant = INCOGNITO_OUTLINE_VARIANT;
        divider = 0x1FFFFFFF;
        inverseSurface = 0xFFE3E3E3;
        inverseOnSurface = 0xFF1F1F1F;
        inversePrimary = 0xFF0B57D0;
        error = 0xFFF2B8B5;
        onError = 0xFF601410;
        errorContainer = 0xFF8C1D18;
        onErrorContainer = 0xFFF9DEDC;
        disabledContainer = alpha(text, .12f);
        disabledContent = alpha(text, .38f);
        warning = 0xFFFCD34D;
        warningContainer = 0xFF3B2E12;
        success = 0xFF81C995;
        successContainer = 0xFF1E3A2A;
        int[][] states = {{-android.R.attr.state_enabled, -android.R.attr.state_checked},
                {-android.R.attr.state_enabled, android.R.attr.state_checked},
                {android.R.attr.state_checked, android.R.attr.state_pressed},
                {android.R.attr.state_checked}, {android.R.attr.state_pressed}, {}};
        switchThumb = new ColorStateList(states, new int[]{alpha(text, .38f), panel,
                INCOGNITO_PRIMARY_CONTAINER, onPrimary, secondaryText, outline});
        switchTrack = new ColorStateList(states, new int[]{alpha(surfaceHighest, .12f), alpha(text, .12f),
                primary, primary, surfaceHighest, surfaceHighest});
        switchOutline = new ColorStateList(new int[][]{{android.R.attr.state_checked},
                        {-android.R.attr.state_enabled}, {}},
                new int[]{Color.TRANSPARENT, alpha(text, .12f), outline});
    }

    UiPalette(Context host) {
        dark = NativeUi.dark(host);
        incognito = false;
        text = semantic(host, "colorOnSurface", android.R.attr.textColorPrimary,
                dynamic(host, "on_surface", dark ? "neutral1_100" : "neutral1_900", Color.WHITE));
        secondaryText = semantic(host, "colorOnSurfaceVariant", android.R.attr.textColorSecondary,
                dynamic(host, "on_surface_variant", dark ? "neutral2_200" : "neutral2_700", text));
        primary = semantic(host, "colorPrimary", android.R.attr.colorAccent,
                dynamic(host, "primary", dark ? "accent1_200" : "accent1_600", text));
        onPrimary = semantic(host, "colorOnPrimary", 0,
                dynamic(host, "on_primary", dark ? "accent1_800" : "accent1_0",
                        luminance(primary) > .179 ? Color.BLACK : Color.WHITE));
        int background = framework(host, android.R.attr.colorBackground, dark ? INCOGNITO_SURFACE : Color.WHITE);
        // Chrome's contained settings use these MD3 roles. Release APKs strip attr names;
        // resolve Android's live dynamic palette before falling back to platform theme colors.
        surface = semantic(host, "colorSurfaceContainerHigh", 0,
                dynamic(host, "surface_container_high", dark ? "neutral1_800" : "neutral1_100", background));
        surfaceContainer = semantic(host, "colorSurfaceContainer", 0,
                dynamic(host, "surface_container", dark ? "neutral1_800" : "neutral1_100",
                        dark ? INCOGNITO_SURFACE_CONTAINER : 0xFFF0F4F9));
        surfaceContainerLow = semantic(host, "colorSurfaceContainerLow", 0,
                dynamic(host, "surface_container_low", dark ? "neutral1_900" : "neutral1_50",
                        dark ? INCOGNITO_SURFACE_CONTAINER_LOW : 0xFFF8FAFD));
        group = semantic(host, "colorSurfaceBright", 0,
                dynamic(host, "surface_bright", dark ? "neutral1_700" : "neutral1_10",
                        framework(host, android.R.attr.colorBackgroundFloating, background)));
        panel = semantic(host, "colorSurface", 0,
                dynamic(host, "surface", dark ? "neutral1_900" : "neutral1_10", background));
        dialogSurface = dark
                ? semantic(host, "colorSurfaceContainerHigh", 0,
                        dynamic(host, "surface_container_high", "neutral1_800", INCOGNITO_SURFACE_CONTAINER_HIGH))
                : semantic(host, "colorSurfaceContainerHigh", 0,
                        dynamic(host, "surface_bright", "neutral1_10", Color.WHITE));
        surfaceHighest = semantic(host, "colorSurfaceContainerHighest", 0,
                dynamic(host, "surface_container_highest", dark ? "neutral1_700" : "neutral1_200", group));
        int fallbackOutline = dynamic(host, "outline", dark ? "neutral2_400" : "neutral2_500", secondaryText);
        if (dark ? luminance(fallbackOutline) > 0.85 : luminance(fallbackOutline) < 0.04) {
            Integer tone = systemColor(host, dark ? "system_neutral2_400" : "system_neutral2_500");
            fallbackOutline = tone != null ? tone : (dark ? 0xFF938F99 : 0xFF74777F);
        }
        outline = semantic(host, "colorOutline", 0, fallbackOutline);
        outlineVariant = semantic(host, "colorOutlineVariant", 0,
                dynamic(host, "outline_variant", dark ? "neutral2_700" : "neutral2_200", alpha(outline, .35f)));
        secondaryContainer = semantic(host, "colorSecondaryContainer", 0,
                dynamic(host, "secondary_container", dark ? "accent2_700" : "accent2_100",
                        alpha(primary, dark ? .24f : .14f)));
        int effectiveSecondary = compositeOver(secondaryContainer, panel);
        int resolvedOnSecondary = semantic(host, "colorOnSecondaryContainer", 0,
                dynamic(host, "on_secondary_container", dark ? "accent2_100" : "accent2_900", text));
        onSecondaryContainer = ensureContrast(
                resolvedOnSecondary,
                effectiveSecondary,
                systemColor(host, dark ? "system_accent2_100" : "system_accent2_900"),
                text,
                7.0);
        inverseSurface = semantic(host, "colorInverseSurface", 0,
                dynamic(host, "inverse_surface", dark ? "neutral1_100" : "neutral1_800",
                        dark ? 0xFFE2E5EE : 0xFF2D313A));
        inverseOnSurface = semantic(host, "colorInverseOnSurface", 0,
                dynamic(host, "inverse_on_surface", dark ? "neutral1_800" : "neutral1_50",
                        dark ? 0xFF191C22 : 0xFFF2F4F8));
        inversePrimary = semantic(host, "colorInversePrimary", 0,
                dynamic(host, "inverse_primary", dark ? "accent1_600" : "accent1_200",
                        dark ? 0xFF1D4ED8 : 0xFFB4C8FF));
        divider = dark ? 0x1FFFFFFF : 0x14000000;
        error = semantic(host, "colorError", 0,
                dynamic(host, "error", dark ? "error_200" : "error_600", dark ? 0xFFF2B8B5 : 0xFFB3261E));
        onError = semantic(host, "colorOnError", 0,
                dynamic(host, "on_error", dark ? "error_800" : "error_0",
                        luminance(error) > .179 ? 0xFF601410 : Color.WHITE));
        errorContainer = semantic(host, "colorErrorContainer", 0,
                dynamic(host, "error_container", dark ? "error_700" : "error_100", dark ? 0xFF8C1D18 : 0xFFF9DEDC));
        onErrorContainer = semantic(host, "colorOnErrorContainer", 0,
                dynamic(host, "on_error_container", dark ? "error_100" : "error_900", dark ? 0xFFF9DEDC : 0xFF410E0B));
        disabledContainer = alpha(text, .12f);
        disabledContent = alpha(text, .38f);
        warning = dark ? 0xFFFCD34D : 0xFF8C5000;
        warningContainer = dark ? 0xFF3B2E12 : 0xFFFEF3C7;
        success = dark ? 0xFF81C995 : 0xFF137333;
        successContainer = dark ? 0xFF1E3A2A : 0xFFE6F4EA;
        int onTrack = semantic(host, "colorPrimaryContainer", 0,
                dynamic(host, "primary_container", dark ? "accent1_700" : "accent1_100", primary));
        int offTrack = semantic(host, "colorSurfaceContainerHighest", 0,
                dynamic(host, "surface_container_highest", dark ? "neutral1_800" : "neutral1_100", group));
        int baseSurface = panel;
        int[][] states = {{-android.R.attr.state_enabled, -android.R.attr.state_checked},
                {-android.R.attr.state_enabled, android.R.attr.state_checked},
                {android.R.attr.state_checked, android.R.attr.state_pressed},
                {android.R.attr.state_checked}, {android.R.attr.state_pressed}, {}};
        // Read color selectors only; never create or inflate a host widget.
        switchThumb = selector(host, "mtrl_switch_thumb_tint", new ColorStateList(states, new int[]{alpha(text, .38f), baseSurface,
                        onTrack, onPrimary, secondaryText, outline}));
        switchTrack = selector(host, "mtrl_switch_track_tint", new ColorStateList(states, new int[]{alpha(offTrack, .12f), alpha(text, .12f),
                        primary, primary, offTrack, offTrack}));
        switchOutline = selector(host, "mtrl_switch_track_decoration_tint", new ColorStateList(new int[][]{{android.R.attr.state_checked},
                        {-android.R.attr.state_enabled}, {}},
                        new int[]{Color.TRANSPARENT, alpha(text, .12f), outline}));
    }

    private int dynamic(Context host, String role, String legacyTone, int fallback) {
        Integer color = systemColor(host, "system_" + role + (dark ? "_dark" : "_light"));
        if (color == null) color = systemColor(host, "system_" + legacyTone);
        return color == null ? fallback : color;
    }

    private static Integer systemColor(Context host, String name) {
        // Resolve by public Android resource name, never a Chrome-version-specific ID.
        int id = host.getResources().getIdentifier(name, "color", "android");
        if (id == 0) return null;
        try { return host.getResources().getColor(id, host.getTheme()); }
        catch (Resources.NotFoundException | UnsupportedOperationException unavailable) { return null; }
    }

    private static int framework(Context host, int attribute, int fallback) {
        Integer color = read(host, attribute);
        return color == null ? fallback : color;
    }

    private static int alpha(int color, float opacity) {
        return (color & 0xffffff) | (Math.round(Color.alpha(color) * opacity) << 24);
    }

    private static ColorStateList selector(Context host, String name, ColorStateList fallback) {
        int named = host.getResources().getIdentifier(name, "color", host.getPackageName());
        if (named != 0) {
            try { return host.getResources().getColorStateList(named, host.getTheme()); }
            catch (Resources.NotFoundException | UnsupportedOperationException unavailable) { }
        }
        return fallback;
    }

    private static int semantic(Context host, String name, int frameworkId, int fallback) {
        int named = host.getResources().getIdentifier(name, "attr", host.getPackageName());
        if (named == 0) {
            String alias = inverseAlias(name);
            if (alias != null) named = host.getResources().getIdentifier(alias, "attr", host.getPackageName());
        }
        if (named == 0) named = ChromeHostResolver.themeAttr(host, name);
        Integer color = read(host, named);
        if (color == null) color = read(host, frameworkId);
        return color == null ? fallback : color;
    }

    private static String inverseAlias(String name) {
        return switch (name) {
            case "colorInverseSurface" -> "colorSurfaceInverse";
            case "colorInverseOnSurface" -> "colorOnSurfaceInverse";
            case "colorInversePrimary" -> "colorPrimaryInverse";
            default -> null;
        };
    }

    private static Integer read(Context host, int attr) {
        if (attr == 0) return null;
        TypedArray values = null;
        try {
            values = host.obtainStyledAttributes(new int[]{attr});
            if (!values.hasValue(0)) return null;
            android.content.res.ColorStateList colors = values.getColorStateList(0);
            if (colors == null) return null;
            int color = colors.getColorForState(new int[]{android.R.attr.state_enabled}, colors.getDefaultColor());
            return Color.alpha(color) == 0 ? null : color;
        } catch (Resources.NotFoundException | UnsupportedOperationException invalid) {
            return null;
        } finally { if (values != null) values.recycle(); }
    }

    static int compositeOver(int overlay, int background) {
        int a = (overlay >>> 24) & 0xFF;
        if (a == 255) return overlay;
        int inv = 255 - a;
        int r = (((overlay >>> 16) & 0xFF) * a + ((background >>> 16) & 0xFF) * inv + 127) / 255;
        int g = (((overlay >>> 8) & 0xFF) * a + ((background >>> 8) & 0xFF) * inv + 127) / 255;
        int b = ((overlay & 0xFF) * a + (background & 0xFF) * inv + 127) / 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    static double contrastRatio(int fg, int bg) {
        double l1 = luminance(compositeOver(fg, bg));
        double l2 = luminance(bg);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    static int ensureContrast(int candidate, int background, Integer preferredFallback,
                              int ultimateFallback, double minRatio) {
        if (contrastRatio(candidate, background) >= minRatio) return candidate;
        if (preferredFallback != null && contrastRatio(preferredFallback, background) >= minRatio) {
            return preferredFallback;
        }
        return ultimateFallback;
    }

    private static double luminance(int color) {
        return .2126 * linear((color >>> 16) & 0xFF)
                + .7152 * linear((color >>> 8) & 0xFF)
                + .0722 * linear(color & 0xFF);
    }
    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
    }
}
