package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;


import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.widget.Switch;

/** Framework widgets with module-owned geometry and a separate host color snapshot. */
public final class NativeUi {
    public static final int DIALOG_COMPACT = 380, DIALOG_WIDE = 420;
    private static final int[][] ENABLED_STATES = {{-android.R.attr.state_enabled}, {}};

    public static boolean dark(Context context) {
        TypedValue value = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.isLightTheme, value, true)) return value.data == 0;
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static boolean isIncognito(Context context) {
        return palette(context).incognito;
    }

    public static Context settingsContext(Context context) {
        if (context instanceof ThemeContext) return context;
        return new ThemeContext(context, palette(context));
    }

    public static Context themedSettingsContext(Context context, boolean dark) {
        if (dark(context) == dark) return settingsContext(context);
        // Override only resources. A standalone configuration context loses the Activity's
        // WindowManager, so a themed menu opened from an opposite window has no application token.
        Configuration config = new Configuration();
        config.uiMode = dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        ContextThemeWrapper override = new ContextThemeWrapper(context, 0);
        override.applyOverrideConfiguration(config);
        var theme = override.getResources().newTheme();
        theme.applyStyle(dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar, true);
        Context themed = new ContextThemeWrapper(override, theme);
        return new ThemeContext(themed, new UiPalette(themed));
    }

    static Context darkSettingsContext(Context context) {
        return themedSettingsContext(context, true);
    }

    static Context incognitoSettingsContext(Context context) {
        if (context instanceof ThemeContext tc && tc.palette.incognito) return context;
        Context nightBase = context;
        if (!dark(context)) {
            Configuration config = new Configuration();
            config.uiMode = Configuration.UI_MODE_NIGHT_YES;
            ContextThemeWrapper night = new ContextThemeWrapper(context, 0);
            night.applyOverrideConfiguration(config);
            var theme = night.getResources().newTheme();
            theme.applyStyle(android.R.style.Theme_Material_NoActionBar, true);
            nightBase = new ContextThemeWrapper(night, theme);
        }
        return new ThemeContext(nightBase, UiPalette.incognito());
    }

    private static final class ThemeContext extends ContextThemeWrapper {
        final UiPalette palette;
        ThemeContext(Context base, UiPalette palette) {
            // Start with an empty theme so inherited host widget styles cannot leak in.
            super(base, base.getResources().newTheme());
            this.palette = palette;
            getTheme().applyStyle(palette.dark ? android.R.style.Theme_Material_NoActionBar
                    : android.R.style.Theme_Material_Light_NoActionBar, true);
        }
    }

    private static UiPalette palette(Context context) {
        // Dialog and popup contexts add wrappers around ours; never sample their platform theme.
        Context current = context;
        for (int depth = 0; depth < 32 && current != null; depth++) {
            if (current instanceof ThemeContext themed) return themed.palette;
            if (!(current instanceof ContextWrapper wrapper)) break;
            Context base = wrapper.getBaseContext();
            if (base == current) break;
            current = base;
        }
        return new UiPalette(context);
    }

    public static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public static int color(Context context, int attribute) {
        if (attribute == android.R.attr.textColorPrimary) return palette(context).text;
        if (attribute == android.R.attr.textColorSecondary) return palette(context).secondaryText;
        throw new IllegalArgumentException("Unknown native UI color");
    }
    public static int accent(Context context) { return palette(context).primary; }
    public static int onAccent(Context context) { return palette(context).onPrimary; }
    public static int error(Context context) { return palette(context).error; }
    public static int onError(Context context) { return palette(context).onError; }
    public static int errorContainer(Context context) { return palette(context).errorContainer; }
    public static int onErrorContainer(Context context) { return palette(context).onErrorContainer; }
    public static int disabledContainer(Context context) { return palette(context).disabledContainer; }
    public static int disabledContent(Context context) { return palette(context).disabledContent; }
    public static int warning(Context context) { return palette(context).warning; }
    public static int warningContainer(Context context) { return palette(context).warningContainer; }
    public static int success(Context context) { return palette(context).success; }
    public static int successContainer(Context context) { return palette(context).successContainer; }
    public static int divider(Context context) { return palette(context).divider; }
    public static int outlineVariant(Context context) { return palette(context).outlineVariant; }
    public static int secondaryContainer(Context context) { return palette(context).secondaryContainer; }
    public static int onSecondaryContainer(Context context) { return palette(context).onSecondaryContainer; }
    public static int inverseSurface(Context context) { return palette(context).inverseSurface; }
    public static int inverseOnSurface(Context context) { return palette(context).inverseOnSurface; }
    public static int inversePrimary(Context context) { return palette(context).inversePrimary; }
    public static int surfaceHighest(Context context) { return palette(context).surfaceHighest; }
    public static int groupSurface(Context context) { return palette(context).group; }
    public static int surface(Context context) { return palette(context).surface; }
    public static int surfaceContainer(Context context) { return palette(context).surfaceContainer; }
    public static int surfaceContainerLow(Context context) { return palette(context).surfaceContainerLow; }
    public static int dialogSurface(Context context) { return palette(context).dialogSurface; }
    public static int panelSurface(Context context) { return palette(context).panel; }
    public static int readableWidth(Context context, int maxDp) {
        return Math.min(context.getResources().getDisplayMetrics().widthPixels, dp(context, maxDp));
    }
    public static android.widget.LinearLayout maxWidthColumn(Context context, int maxWidthDp) {
        int maxPx = dp(context, maxWidthDp);
        android.widget.LinearLayout column = new android.widget.LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED) {
                    int capped = Math.min(MeasureSpec.getSize(widthSpec), maxPx);
                    widthSpec = MeasureSpec.makeMeasureSpec(capped, MeasureSpec.getMode(widthSpec));
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        column.setOrientation(android.widget.LinearLayout.VERTICAL);
        return column;
    }
    public static GradientDrawable surface(Context context, int radius) { return shape(context, surface(context), radius); }
    public static GradientDrawable dialogBackground(Context context) {
        GradientDrawable bg = shape(context, dialogSurface(context), UiMetrics.DIALOG_RADIUS);
        if (palette(context).dark) {
            bg.setStroke(Math.max(1, dp(context, 1)), outlineVariant(context));
        }
        return bg;
    }
    public static GradientDrawable shape(Context context, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color); shape.setCornerRadius(dp(context, radius));
        return shape;
    }

    /** M3 Expressive grouped-list item shape: 20dp outer corners, 5dp inner corners. */
    public static GradientDrawable groupedItemShape(Context context, int color, int index, int total) {
        return groupedItemShape(context, color, index, total, UiMetrics.GROUP_RADIUS, UiMetrics.INNER_RADIUS);
    }

    public static GradientDrawable groupedItemShape(Context context, int color, int index, int total,
                                                    int outerRadiusDp, int innerRadiusDp) {
        return rowShape(context, color, index == 0 ? outerRadiusDp : innerRadiusDp,
                index == total - 1 ? outerRadiusDp : innerRadiusDp);
    }

    static GradientDrawable rowShape(Context context, int color, int topRadiusDp, int bottomRadiusDp) {
        float top = dp(context, topRadiusDp);
        float bottom = dp(context, bottomRadiusDp);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadii(new float[]{top, top, top, top, bottom, bottom, bottom, bottom});
        return shape;
    }

    static ColorStateList enabledColors(int color) {
        return new ColorStateList(ENABLED_STATES, new int[]{(color & 0xffffff) | 0x61000000, color});
    }
    public static void selectable(View view) {
        selectable(view, 0);
    }
    public static void selectable(View view, int radius) {
        selectable(view, radius, accent(view.getContext()));
    }
    public static void selectable(View view, int radius, int rippleColor) {
        int alpha = dark(view.getContext()) ? 0x3A000000 : 0x2E000000;
        view.setForeground(new RippleDrawable(ColorStateList.valueOf((rippleColor & 0xffffff) | alpha),
                null, shape(view.getContext(), Color.WHITE, radius)));
        view.setFocusable(true);
    }
    public static void selectable(View view, float[] radii) {
        int tint = accent(view.getContext());
        int alpha = dark(view.getContext()) ? 0x3A000000 : 0x2E000000;
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadii(radii);
        view.setForeground(new RippleDrawable(ColorStateList.valueOf((tint & 0xffffff) | alpha),
                null, mask));
        view.setFocusable(true);
    }

    /** Tactile press-scale feedback using StateListAnimator without animating elevation. */
    public static void pressable(View view, float pressedScale) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            view.setStateListAnimator(null);
            return;
        }
        android.animation.StateListAnimator sla = new android.animation.StateListAnimator();
        android.animation.AnimatorSet down = new android.animation.AnimatorSet();
        down.playTogether(
                android.animation.ObjectAnimator.ofFloat(view, View.SCALE_X, pressedScale),
                android.animation.ObjectAnimator.ofFloat(view, View.SCALE_Y, pressedScale));
        down.setDuration(90);
        down.setInterpolator(new android.view.animation.DecelerateInterpolator());
        android.animation.AnimatorSet up = new android.animation.AnimatorSet();
        up.playTogether(
                android.animation.ObjectAnimator.ofFloat(view, View.SCALE_X, 1f),
                android.animation.ObjectAnimator.ofFloat(view, View.SCALE_Y, 1f));
        up.setDuration(160);
        up.setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f));
        sla.addState(new int[]{android.R.attr.state_pressed}, down);
        sla.addState(new int[0], up);
        view.setStateListAnimator(sla);
    }
    public static void selectableGrouped(View view, int index, int total) {
        Context context = view.getContext();
        float top = dp(context, index == 0 ? UiMetrics.GROUP_RADIUS : UiMetrics.INNER_RADIUS);
        float bottom = dp(context, index == total - 1 ? UiMetrics.GROUP_RADIUS : UiMetrics.INNER_RADIUS);
        selectable(view, new float[]{top, top, top, top, bottom, bottom, bottom, bottom});
    }

    void icon(Button button, Icon name) {
        ChromeUiIcon icon = new ChromeUiIcon(button.getContext(), name);
        icon.setBounds(0, 0, icon.getIntrinsicWidth(), icon.getIntrinsicHeight());
        button.setCompoundDrawablesRelative(icon, null, null, null);
        button.setCompoundDrawableTintList(button.getTextColors());
        button.setCompoundDrawablePadding(dp(button.getContext(), 8));
    }
    static void centeredIcon(Button button, Icon name) {
        button.setForeground(new ChromeUiIcon(button.getContext(), name));
        button.setForegroundTintList(button.getTextColors());
        button.setForegroundGravity(Gravity.CENTER);
    }

    Button button(Context context) { return button(context, false); }

    /** M3 Filled button (primary=true) or Filled Tonal button (primary=false), 40dp visual pill in 48dp target. */
    public Button button(Context context, boolean primary) {
        Context themed = settingsContext(context);
        return primary
                ? pillButton(themed, accent(themed), Color.TRANSPARENT, onAccent(themed), false)
                : pillButton(themed, secondaryContainer(themed), Color.TRANSPARENT, onSecondaryContainer(themed), false);
    }

    /** M3 Outlined button: crisp 40dp visual pill (48dp touch target) with 1dp outlineVariant stroke. */
    public Button outlinedButton(Context context) {
        Context themed = settingsContext(context);
        return pillButton(themed, Color.TRANSPARENT, outlineVariant(themed), accent(themed), false);
    }

    /** Compact M3 Outlined pill (36dp visual height, 48dp touch target) for dense card/drawer action rows. */
    Button compactOutlinedButton(Context context) {
        Context themed = settingsContext(context);
        return pillButton(themed, Color.TRANSPARENT, outlineVariant(themed), accent(themed), true);
    }

    /** Compact M3 Filled pill (36dp visual height, 48dp touch target) for inline primary actions. */
    Button compactPrimaryButton(Context context) {
        Context themed = settingsContext(context);
        return pillButton(themed, accent(themed), Color.TRANSPARENT, onAccent(themed), true);
    }

    /** M3 Filled Danger pill (40dp visual height, 48dp touch target) using error / onError semantic roles. */
    public Button dangerButton(Context context) {
        Context themed = settingsContext(context);
        return pillButton(themed, error(themed), Color.TRANSPARENT, onError(themed), false);
    }

    /** M3 Filled Tonal pill (40dp visual height, 48dp touch target) using secondaryContainer / onSecondaryContainer. */
    public Button tonalButton(Context context) {
        Context themed = settingsContext(context);
        return pillButton(themed, secondaryContainer(themed), Color.TRANSPARENT, onSecondaryContainer(themed), false);
    }

    /** Compact M3 Filled Tonal pill (36dp visual height, 48dp touch target) for compact dialog rows. */
    Button compactNeutralButton(Context context) {
        Context themed = settingsContext(context);
        return pillButton(themed, secondaryContainer(themed), Color.TRANSPARENT, onSecondaryContainer(themed), true);
    }

    /** Compact M3 Tonal Danger pill (36dp visual height, 48dp touch target) using errorContainer / onErrorContainer. */
    Button compactDangerButton(Context context) {
        Context themed = settingsContext(context);
        return pillButton(themed, errorContainer(themed), Color.TRANSPARENT, onErrorContainer(themed), true);
    }

    /** Borderless transparent M3 text button (48dp touch target) with pill state layer. */
    Button textButton(Context context) {
        Context themed = settingsContext(context);
        Button button = pillButton(themed, Color.TRANSPARENT, Color.TRANSPARENT, accent(themed), false);
        button.setMinWidth(dp(themed, 48)); button.setMinimumWidth(dp(themed, 48));
        button.setPaddingRelative(dp(themed, 12), 0, dp(themed, 12), 0);
        return button;
    }

    /** Shared M3 pill button factory with semantic default, pressed, focused, and disabled states. */
    private Button pillButton(Context themed, int fillColor, int strokeColor, int textColor, boolean compact) {
        Button button = new Button(themed, null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setTextSize(compact ? 13 : 14);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setGravity(Gravity.CENTER);
        int minW = dp(themed, compact ? 60 : 72);
        int padH = dp(themed, compact ? 16 : 20);
        int radius = compact ? 18 : 20;
        int insetV = compact ? 6 : 4;
        button.setMinWidth(minW); button.setMinimumWidth(minW);
        button.setMinHeight(dp(themed, UiMetrics.CONTROL_HEIGHT)); button.setMinimumHeight(dp(themed, UiMetrics.CONTROL_HEIGHT));
        button.setPaddingRelative(padH, 0, padH, 0);
        button.setElevation(0); pressable(button, 0.97f);
        button.setBackgroundTintList(null);

        ColorStateList contentColors = new ColorStateList(ENABLED_STATES,
                new int[]{disabledContent(themed), textColor});
        button.setTextColor(contentColors);

        int strokePx = Math.max(1, dp(themed, 1));
        int focusPx = Math.max(2, dp(themed, 2));

        GradientDrawable normalBg = shape(themed, fillColor, radius);
        if (strokeColor != Color.TRANSPARENT) normalBg.setStroke(strokePx, strokeColor);

        GradientDrawable focusedBg = shape(themed, fillColor, radius);
        int focusRing = fillColor == Color.TRANSPARENT ? accent(themed) : textColor;
        focusedBg.setStroke(focusPx, (focusRing & 0xffffff) | 0x99000000);

        GradientDrawable disabledBg = shape(themed,
                fillColor == Color.TRANSPARENT ? Color.TRANSPARENT : disabledContainer(themed), radius);
        if (strokeColor != Color.TRANSPARENT) disabledBg.setStroke(strokePx, disabledContainer(themed));

        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, disabledBg);
        states.addState(new int[]{android.R.attr.state_focused}, focusedBg);
        states.addState(new int[]{}, normalBg);

        int rippleAlpha = dark(themed) ? 0x38000000 : 0x2C000000;
        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf((textColor & 0xffffff) | rippleAlpha),
                states, shape(themed, Color.WHITE, radius));
        button.setBackground(insetVertical(themed, ripple, insetV));
        return button;
    }

    /** Creates an M3 Basic Dialog root container with 28dp Extra Large shape and 24dp outer padding. */
    public static android.widget.LinearLayout dialogContainer(Context context) {
        Context themed = settingsContext(context);
        android.widget.LinearLayout box = new android.widget.LinearLayout(themed);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int padding = dp(themed, UiMetrics.DIALOG_PADDING);
        box.setPaddingRelative(padding, padding, padding, dp(themed, 20));
        box.setBackground(dialogBackground(themed));
        box.setElevation(dp(themed, 6));
        return box;
    }

    /** M3 Basic Dialog hero icon badge (44dp circular container + 22dp vector icon) for non-color affordance. */
    public static View dialogHeroIcon(Context context, Icon iconName, int containerColor, int iconColor) {
        Context themed = settingsContext(context);
        FrameLayout badge = new FrameLayout(themed);
        badge.setBackground(shape(themed, containerColor, 22));
        badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        android.widget.ImageView glyph = new android.widget.ImageView(themed);
        ChromeUiIcon drawable = new ChromeUiIcon(themed, iconName);
        drawable.setTint(iconColor);
        glyph.setImageDrawable(drawable);
        int glyphPx = dp(themed, 22);
        badge.addView(glyph, new FrameLayout.LayoutParams(glyphPx, glyphPx, Gravity.CENTER));
        int badgePx = dp(themed, 44);
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(badgePx, badgePx);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = dp(themed, 14);
        badge.setLayoutParams(lp);
        return badge;
    }

    /** M3 Dialog headline (20sp medium, onSurface, accessibilityHeading). */
    public static android.widget.TextView dialogTitle(Context context, String text, boolean centered) {
        Context themed = settingsContext(context);
        android.widget.TextView title = new android.widget.TextView(themed);
        title.setText(text);
        title.setTextSize(UiMetrics.TITLE);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setTextColor(color(themed, android.R.attr.textColorPrimary));
        title.setAccessibilityHeading(true);
        if (centered) title.setGravity(Gravity.CENTER_HORIZONTAL);
        return title;
    }

    /** M3 Dialog supporting text (14sp onSurfaceVariant, 1.42 line spacing). */
    public static android.widget.TextView dialogBody(Context context, String text, boolean centered) {
        Context themed = settingsContext(context);
        android.widget.TextView body = new android.widget.TextView(themed);
        body.setText(text);
        body.setTextSize(UiMetrics.BODY);
        body.setLineSpacing(0f, 1.42f);
        body.setTextColor(color(themed, android.R.attr.textColorSecondary));
        if (centered) body.setGravity(Gravity.CENTER_HORIZONTAL);
        return body;
    }

    /** Applies system-bar and display-cutout insets as padding while allowing edge-to-edge scrolling. */
    public static void applySystemBarInsets(View target) {
        if (target instanceof android.view.ViewGroup group) group.setClipToPadding(false);
        final int padL = target.getPaddingLeft();
        final int padT = target.getPaddingTop();
        final int padR = target.getPaddingRight();
        final int padB = target.getPaddingBottom();
        target.setOnApplyWindowInsetsListener((v, insets) -> {
            int l, t, r, b;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                l = bars.left; t = bars.top; r = bars.right; b = bars.bottom;
            } else {
                l = insets.getSystemWindowInsetLeft();
                t = insets.getSystemWindowInsetTop();
                r = insets.getSystemWindowInsetRight();
                b = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(padL + l, padT + t, padR + r, padB + b);
            return insets;
        });
        target.requestApplyInsets();
    }

    /** Presents a Dialog with unified M3 window sizing (280dp..maxWidthDp), transparent chrome, and dim scrim. */
    static boolean showDialog(android.app.Activity activity, android.app.Dialog dialog) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        try {
            dialog.show();
            return dialog.isShowing();
        } catch (android.view.WindowManager.BadTokenException | android.view.WindowManager.InvalidDisplayException unavailable) {
            return false;
        }
    }

    public static boolean presentDialog(android.app.Activity activity, android.app.Dialog dialog, View content, int maxWidthDp) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        Context ctx = content.getContext();
        dialog.setContentView(content);
        android.view.Window window = dialog.getWindow();
        if (window != null) {
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            window.setElevation(0f);
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.40f);
            window.setGravity(Gravity.CENTER);
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                window.setBackgroundBlurRadius(0);
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            }
            View decor = window.getDecorView();
            // Keep an alpha surface even on hosts whose decor defaults to opaque.
            window.setFormat(android.graphics.PixelFormat.TRANSLUCENT);
            decor.setBackgroundColor(Color.TRANSPARENT);
            decor.setElevation(0f);
            decor.setPadding(0, 0, 0, 0);
            View contentRoot = window.findViewById(android.R.id.content);
            if (contentRoot != null) contentRoot.setBackground(null);
        }
        if (!showDialog(activity, dialog)) return false;
        if (window != null) {
            int screenW = activity.getWindow().getDecorView().getWidth();
            if (screenW <= 0) screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int width = Math.min(screenW - dp(ctx, 48), dp(ctx, maxWidthDp));
            width = Math.max(Math.min(screenW - dp(ctx, 32), dp(ctx, 280)), width);
            window.setLayout(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        return true;
    }

    /** Action row that stays horizontal when buttons fit, and stacks full-width with the affirmative action first when cramped. */
    public static android.widget.LinearLayout dialogActions(Context context, boolean expandPrimary) {
        return new DialogActions(context, expandPrimary);
    }

    private static final class DialogActions extends android.widget.LinearLayout {
        private final int gap;
        private final boolean expandPrimary;

        DialogActions(Context context, boolean expandPrimary) {
            super(context);
            this.expandPrimary = expandPrimary;
            this.gap = dp(context, UiMetrics.ACTION_GAP);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            GradientDrawable spacer = new GradientDrawable();
            spacer.setColor(Color.TRANSPARENT);
            spacer.setSize(gap, gap);
            setDividerDrawable(spacer);
            setShowDividers(SHOW_DIVIDER_MIDDLE);
        }

        @Override protected void onMeasure(int width, int height) {
            int count = getChildCount();
            if (count >= 2) {
                int natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                int totalWidth = getPaddingLeft() + getPaddingRight() + gap * (count - 1);
                for (int i = 0; i < count; i++) {
                    View child = getChildAt(i);
                    child.measure(natural, natural);
                    totalWidth += child.getMeasuredWidth();
                }
                boolean stack = MeasureSpec.getMode(width) != MeasureSpec.UNSPECIFIED
                        && totalWidth > MeasureSpec.getSize(width);
                int direction = stack ? VERTICAL : HORIZONTAL;
                if (getOrientation() != direction) {
                    setOrientation(direction);
                    for (int i = count - 2; i >= 0; i--) {
                        bringChildToFront(getChildAt(i));
                    }
                }
                for (int i = 0; i < count; i++) {
                    LayoutParams lp = (LayoutParams) getChildAt(i).getLayoutParams();
                    boolean primary = expandPrimary && count == 2 && i == (stack ? 0 : 1);
                    lp.width = stack ? LayoutParams.MATCH_PARENT : (primary ? 0 : LayoutParams.WRAP_CONTENT);
                    lp.weight = primary && !stack ? 1f : 0f;
                }
            } else if (getOrientation() != HORIZONTAL) {
                setOrientation(HORIZONTAL);
            }
            super.onMeasure(width, height);
        }
    }

    /** Borderless 48x48 M3 icon button with circular ripple (keeps foreground free for centeredIcon). */
    Button iconButton(Context context) {
        Button button = button(context, false);
        Context themed = button.getContext();
        button.setMinWidth(0); button.setMinimumWidth(0);
        button.setMinHeight(0); button.setMinimumHeight(0);
        button.setPadding(0, 0, 0, 0);
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf((accent(themed) & 0xffffff) | 0x20000000),
                null, shape(themed, Color.WHITE, 24)));
        return button;
    }

    /**
     * M3 Expressive Connected Button Group icon item (44dp visual height in 48dp touch target).
     * Outer corners use 20dp radius; inner corners use 6dp radius.
     * tone: 0 = neutral surface, 1 = filled primary, 2 = neutral surface with error-tinted icon.
     */
    Button connectedIconButton(Context context, Icon iconName, String description,
                               int index, int total, int tone) {
        Context themed = settingsContext(context);
        int fillColor, iconColor;
        if (tone == 1) {
            fillColor = accent(themed);
            iconColor = onAccent(themed);
        } else if (tone == 2) {
            fillColor = Color.TRANSPARENT;
            iconColor = error(themed);
        } else {
            fillColor = surface(themed);
            iconColor = color(themed, android.R.attr.textColorPrimary);
        }

        Button button = new Button(themed, null, android.R.attr.borderlessButtonStyle);
        button.setText("");
        button.setMinWidth(0); button.setMinimumWidth(0);
        button.setMinHeight(dp(themed, UiMetrics.CONTROL_HEIGHT)); button.setMinimumHeight(dp(themed, UiMetrics.CONTROL_HEIGHT));
        button.setPadding(0, 0, 0, 0);
        button.setElevation(0); pressable(button, 0.92f);
        button.setBackgroundTintList(null);
        button.setContentDescription(description);
        button.setTooltipText(description);

        ColorStateList contentColors = new ColorStateList(ENABLED_STATES,
                new int[]{disabledContent(themed), iconColor});
        button.setTextColor(contentColors);

        boolean rtl = themed.getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        boolean startOuter = index == 0;
        boolean endOuter = index == total - 1;
        float leftR = dp(themed, (rtl ? endOuter : startOuter) ? 20 : 6);
        float rightR = dp(themed, (rtl ? startOuter : endOuter) ? 20 : 6);
        float[] radii = new float[]{leftR, leftR, rightR, rightR, rightR, rightR, leftR, leftR};

        GradientDrawable normalBg = new GradientDrawable();
        normalBg.setColor(fillColor);
        normalBg.setCornerRadii(radii);

        GradientDrawable focusedBg = new GradientDrawable();
        focusedBg.setColor(fillColor);
        focusedBg.setCornerRadii(radii);
        int focusRing = tone == 0 ? accent(themed) : iconColor;
        focusedBg.setStroke(Math.max(2, dp(themed, 2)), (focusRing & 0xffffff) | 0x99000000);

        GradientDrawable disabledBg = new GradientDrawable();
        disabledBg.setColor(disabledContainer(themed));
        disabledBg.setCornerRadii(radii);

        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadii(radii);

        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled}, disabledBg);
        states.addState(new int[]{android.R.attr.state_focused}, focusedBg);
        states.addState(new int[]{}, normalBg);

        int rippleAlpha = dark(themed) ? 0x38000000 : 0x2C000000;
        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf((iconColor & 0xffffff) | rippleAlpha),
                states, mask);
        button.setBackground(insetVertical(themed, ripple, 2));
        centeredIcon(button, iconName);
        return button;
    }

    /** Styles a Button as a 34dp visual M3 Filter Chip inside a 48dp touch target. */
    static void styleFilterChip(Button chip, boolean active, String label) {
        chip.setSelected(active);
        Context ctx = chip.getContext();
        chip.setText((active ? "✓ " : "") + label);
        chip.setTextSize(UiMetrics.SUPPORTING);
        chip.setMinWidth(dp(ctx, 56)); chip.setMinimumWidth(dp(ctx, 56));
        chip.setMinHeight(dp(ctx, UiMetrics.CONTROL_HEIGHT)); chip.setMinimumHeight(dp(ctx, UiMetrics.CONTROL_HEIGHT));
        chip.setPaddingRelative(dp(ctx, 14), 0, dp(ctx, 14), 0);
        chip.setBackgroundTintList(null);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(ctx, 8));
        if (active) {
            bg.setColor(secondaryContainer(ctx));
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(Math.max(1, dp(ctx, 1)), outlineVariant(ctx));
        }
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf((accent(ctx) & 0xffffff) | 0x20000000),
                bg, shape(ctx, Color.WHITE, 8));
        chip.setBackground(insetVertical(ctx, ripple, 7));
        chip.setTextColor(active ? onSecondaryContainer(ctx) : color(ctx, android.R.attr.textColorSecondary));
    }

    private static android.graphics.drawable.InsetDrawable insetVertical(
            Context context, android.graphics.drawable.Drawable inner, int insetDp) {
        int inset = dp(context, insetDp);
        return new android.graphics.drawable.InsetDrawable(inner, 0, inset, 0, inset);
    }

    public static void snackbar(View anchor, String message, String actionLabel, Runnable action) {
        SnackbarOverlay.show(anchor, message, actionLabel, action);
    }

    FrameLayout card(Context context) {
        FrameLayout card = new FrameLayout(context);
        card.setBackground(shape(context, groupSurface(context), 16));
        card.setClipToOutline(true);
        return card;
    }
    // Single-action rows expose the current switch state without a second focus stop.
    static void makeCheckable(View row, CompoundButton control) {
        control.setFocusable(false);
        control.setClickable(false);
        control.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(control.getAccessibilityClassName());
                info.setCheckable(true);
                info.setChecked(control.isChecked());
            }
        });
    }

    public CompoundButton toggle(Context context) {
        context = settingsContext(context);
        Switch toggle = new Switch(context);
        toggle.setShowText(false); toggle.setTextSize(UiMetrics.INPUT);
        toggle.setTextColor(enabledColors(color(context, android.R.attr.textColorPrimary)));
        toggle.setMinHeight(dp(context, UiMetrics.CONTROL_HEIGHT)); toggle.setMinimumWidth(dp(context, 48));
        toggle.setSwitchPadding(dp(context, 12));
        UiPalette colors = palette(context);
        // Platform switch artwork contains its own alpha/tints, which wash out MD3 colors.
        // Own the artwork while retaining native touch, animation and accessibility behavior.
        int inset = dp(context, 4);
        GradientDrawable track = new GradientDrawable() {
            @Override public boolean getPadding(android.graphics.Rect padding) {
                padding.set(inset, 0, inset, 0);
                return true;
            }
        };
        // Native Switch reserves two handle widths plus track padding: 24 * 2 + 4 * 2.
        track.setCornerRadius(dp(context, 16)); track.setSize(dp(context, 56), dp(context, 32));
        track.setColor(colors.switchTrack); track.setStroke(dp(context, 2), colors.switchOutline);
        toggle.setThumbTintList(null); toggle.setTrackTintList(null);
        toggle.setThumbDrawable(new SwitchThumbDrawable(colors.switchThumb, dp(context, 24), dp(context, 32)));
        toggle.setTrackDrawable(track);
        toggle.setSplitTrack(false); toggle.setSwitchMinWidth(dp(context, 56));
        toggle.setGravity(Gravity.CENTER_VERTICAL);
        toggle.setBackground(new RippleDrawable(ColorStateList.valueOf((colors.primary & 0xffffff) | 0x20000000),
                null, shape(context, Color.WHITE, 24)));
        return toggle;
    }

    /** Proportionate 42x24dp switch for compact inline drawers, preserving a 48dp touch target. */
    public CompoundButton compactToggle(Context context) {
        context = settingsContext(context);
        Switch toggle = new Switch(context);
        toggle.setShowText(false); toggle.setTextSize(UiMetrics.INPUT);
        toggle.setTextColor(enabledColors(color(context, android.R.attr.textColorPrimary)));
        toggle.setMinHeight(dp(context, UiMetrics.CONTROL_HEIGHT)); toggle.setMinimumWidth(dp(context, 48));
        toggle.setSwitchPadding(dp(context, 8));
        UiPalette colors = palette(context);
        int inset = dp(context, 3);
        GradientDrawable track = new GradientDrawable() {
            @Override public boolean getPadding(android.graphics.Rect padding) {
                padding.set(inset, 0, inset, 0);
                return true;
            }
        };
        // Native Switch reserves two handle widths plus track padding: 18 * 2 + 3 * 2 = 42dp.
        track.setCornerRadius(dp(context, 12)); track.setSize(dp(context, 42), dp(context, 24));
        int strokePx = Math.max(1, Math.round(1.5f * context.getResources().getDisplayMetrics().density));
        track.setColor(colors.switchTrack); track.setStroke(strokePx, colors.switchOutline);
        toggle.setThumbTintList(null); toggle.setTrackTintList(null);
        toggle.setThumbDrawable(new SwitchThumbDrawable(colors.switchThumb, dp(context, 18), dp(context, 24)));
        toggle.setTrackDrawable(track);
        toggle.setSplitTrack(false); toggle.setSwitchMinWidth(dp(context, 42));
        toggle.setGravity(Gravity.CENTER_VERTICAL);
        toggle.setBackground(new RippleDrawable(ColorStateList.valueOf((colors.primary & 0xffffff) | 0x20000000),
                null, shape(context, Color.WHITE, 24)));
        return toggle;
    }
    EditText input(Context context) {
        return styleInput(new EditText(settingsContext(context)));
    }
    private <T extends TextView> T styleInput(T input) {
        Context context = input.getContext();
        input.setTextColor(color(context, android.R.attr.textColorPrimary));
        input.setHintTextColor(color(context, android.R.attr.textColorSecondary));
        input.setTextSize(UiMetrics.INPUT); input.setMinHeight(dp(context, UiMetrics.CONTROL_HEIGHT));
        input.setBackgroundTintList(new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, {}}, new int[]{accent(context), color(context, android.R.attr.textColorSecondary)}));
        return input;
    }
    EditText inputNoAutofill(Context context) {
        // Importance only excludes automatic candidates; explicitly opt out at the View contract
        // too, so a focused URL/search/selector field cannot supply or accept credential autofill.
        EditText input = new EditText(settingsContext(context)) {
            @Override public int getAutofillType() { return View.AUTOFILL_TYPE_NONE; }
            @Override public android.view.autofill.AutofillValue getAutofillValue() { return null; }
            @Override public void autofill(android.view.autofill.AutofillValue value) { }
        };
        return withoutAutofill(input);
    }

    // Chrome's MultiColumnSettings explicitly opens the IME for any EditText it finds.
    TextView manualSearchInput(Context context) {
        TextView input = new TextView(settingsContext(context), null, android.R.attr.editTextStyle) {
            @Override public int getAutofillType() { return View.AUTOFILL_TYPE_NONE; }
            @Override public android.view.autofill.AutofillValue getAutofillValue() { return null; }
            @Override public void autofill(android.view.autofill.AutofillValue value) { }
            @Override public CharSequence getAccessibilityClassName() { return EditText.class.getName(); }
        };
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        input.setMovementMethod(android.text.method.ArrowKeyMovementMethod.getInstance());
        input.setFocusableInTouchMode(true);
        return withoutAutofill(input);
    }

    private <T extends TextView> T withoutAutofill(T input) {
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setAutofillHints((String[]) null);
        if (android.os.Build.VERSION.SDK_INT >= 34) input.setIsCredential(false);
        return styleInput(input);
    }

    /** M3 Outlined Text Field wrapper with persistent label, focus/error border states, optional trailing tonal pill, and inline helper/error text. */
    public final class OutlinedField {
        public final android.widget.LinearLayout root;
        public final EditText input;
        private final android.widget.TextView labelView;
        private final android.widget.LinearLayout box;
        private final android.widget.TextView supporting;
        private final String helperText;
        private boolean hasError;

        OutlinedField(Context context, String label, String hint, String helperText,
                      boolean noAutofill, String trailingLabel, Runnable trailingAction) {
            Context themed = settingsContext(context);
            this.helperText = helperText == null ? "" : helperText;
            root = new android.widget.LinearLayout(themed);
            root.setOrientation(android.widget.LinearLayout.VERTICAL);

            labelView = new android.widget.TextView(themed);
            labelView.setText(label);
            labelView.setTextSize(UiMetrics.CAPTION);
            labelView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            labelView.setTextColor(color(themed, android.R.attr.textColorSecondary));
            labelView.setPaddingRelative(dp(themed, 4), 0, dp(themed, 4), dp(themed, 6));
            root.addView(labelView, new android.widget.LinearLayout.LayoutParams(-1, -2));

            box = new android.widget.LinearLayout(themed);
            box.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setMinimumHeight(dp(themed, 52));
            box.setPaddingRelative(dp(themed, 14), dp(themed, 4),
                    dp(themed, trailingLabel == null ? 14 : 8), dp(themed, 4));
            root.addView(box, new android.widget.LinearLayout.LayoutParams(-1, -2));

            input = noAutofill ? inputNoAutofill(themed) : input(themed);
            input.setHint(hint);
            input.setHintTextColor((color(themed, android.R.attr.textColorSecondary) & 0xffffff) | 0x99000000);
            input.setTextSize(UiMetrics.ROW_TITLE);
            input.setSingleLine(true);
            input.setBackground(null);
            input.setBackgroundTintList(null);
            input.setPadding(0, dp(themed, 8), 0, dp(themed, 8));
            input.setMinHeight(dp(themed, 44));
            input.setContentDescription(label);
            box.addView(input, new android.widget.LinearLayout.LayoutParams(0, -2, 1));

            if (trailingLabel != null && trailingAction != null) {
                Button trail = compactNeutralButton(themed);
                trail.setText(trailingLabel);
                trail.setTextSize(UiMetrics.CAPTION);
                trail.setMinWidth(dp(themed, 52)); trail.setMinimumWidth(dp(themed, 52));
                trail.setPaddingRelative(dp(themed, 12), 0, dp(themed, 12), 0);
                trail.setOnClickListener(v -> trailingAction.run());
                android.widget.LinearLayout.LayoutParams tLp = new android.widget.LinearLayout.LayoutParams(-2, -2);
                tLp.setMarginStart(dp(themed, 8));
                box.addView(trail, tLp);
            }

            supporting = new android.widget.TextView(themed);
            supporting.setTextSize(UiMetrics.CAPTION);
            supporting.setLineSpacing(0f, 1.3f);
            supporting.setPaddingRelative(dp(themed, 4), dp(themed, 5), dp(themed, 4), 0);
            root.addView(supporting, new android.widget.LinearLayout.LayoutParams(-1, -2));

            input.setOnFocusChangeListener((v, focused) -> syncState());
            input.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (hasError) setError(null);
                }
                @Override public void afterTextChanged(android.text.Editable s) {}
            });
            setError(null);
        }

        OutlinedField setMultiline(int minLines, int maxLines) {
            box.setGravity(Gravity.TOP);
            input.setSingleLine(false);
            input.setMinLines(minLines);
            input.setMaxLines(maxLines);
            input.setGravity(Gravity.TOP | Gravity.START);
            return this;
        }

        public void setError(String message) {
            hasError = message != null && !message.isEmpty();
            String shown = hasError ? message : helperText;
            supporting.setText(shown);
            supporting.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
            syncState();
        }

        private void syncState() {
            Context themed = root.getContext();
            boolean focused = input.hasFocus();
            int strokeColor = hasError ? error(themed) : focused ? accent(themed) : outlineVariant(themed);
            int strokeWidth = dp(themed, (hasError || focused) ? 2 : 1);
            GradientDrawable bg = shape(themed, surface(themed), 14);
            bg.setStroke(Math.max(1, strokeWidth), strokeColor);
            box.setBackground(bg);
            labelView.setTextColor(hasError ? error(themed)
                    : focused ? accent(themed) : color(themed, android.R.attr.textColorSecondary));
            supporting.setTextColor(hasError ? error(themed) : color(themed, android.R.attr.textColorSecondary));
        }
    }

    public OutlinedField outlinedField(Context context, String label, String hint, String helperText,
                                boolean noAutofill, String trailingLabel, Runnable trailingAction) {
        return new OutlinedField(context, label, hint, helperText, noAutofill, trailingLabel, trailingAction);
    }

    static void pasteToField(android.app.Activity activity, OutlinedField field, boolean appendLine) {
        android.content.ClipboardManager cb = (android.content.ClipboardManager)
                activity.getSystemService(Context.CLIPBOARD_SERVICE);
        android.content.ClipData clip = cb == null ? null : cb.getPrimaryClip();
        CharSequence text = (clip != null && clip.getItemCount() > 0)
                ? clip.getItemAt(0).coerceToText(activity) : null;
        String pasted = text == null ? "" : text.toString().trim();
        if (pasted.isEmpty()) {
            field.setError(string(activity, R.string.clipboard_is_empty));
            return;
        }
        String current = field.input.getText().toString();
        String next = (appendLine && !current.trim().isEmpty())
                ? (current.endsWith("\n") ? current + pasted : current + "\n" + pasted)
                : pasted;
        field.input.setText(next);
        field.input.setSelection(next.length());
        field.setError(null);
    }

    static android.widget.ScrollView boundedScroll(Context context, float heightFraction) {
        return new android.widget.ScrollView(context) {
            @Override protected void onMeasure(int width, int height) {
                int limit = Math.round(getResources().getDisplayMetrics().heightPixels * heightFraction);
                if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED) {
                    limit = Math.min(limit, MeasureSpec.getSize(height));
                }
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
    }

    public static boolean copyText(Context context, View snackbarAnchor, String clipLabel, String text, String message) {
        return copyText(context, snackbarAnchor, clipLabel, text, message, false);
    }

    static android.content.ClipData textClip(String label, String text, boolean sensitive) {
        android.content.ClipData clip = android.content.ClipData.newPlainText(label, text);
        if (sensitive) {
            android.os.PersistableBundle extras = new android.os.PersistableBundle();
            extras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        return clip;
    }

    static boolean copyText(Context context, View snackbarAnchor, String clipLabel, String text, String message,
            boolean sensitive) {
        try {
            var clipboard = context.getSystemService(android.content.ClipboardManager.class);
            if (clipboard == null) throw new IllegalStateException();
            clipboard.setPrimaryClip(textClip(clipLabel, text, sensitive));
        } catch (RuntimeException unavailable) {
            if (snackbarAnchor != null) snackbar(snackbarAnchor, string(context, R.string.clipboard_unavailable), null, null);
            return false;
        }
        if (snackbarAnchor != null && message != null && !message.isEmpty()) snackbar(snackbarAnchor, message, null, null);
        return true;
    }


    static void focusPageOnAttach(android.view.ViewGroup page) {
        page.setFocusableInTouchMode(true);
        page.setDescendantFocusability(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        page.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                page.requestFocus();
                page.post(() -> {
                    // A tap may have already focused an input: do not hide its keyboard then.
                    if (!page.isAttachedToWindow() || !page.isFocused()) return;
                    android.view.inputmethod.InputMethodManager keyboard =
                            (android.view.inputmethod.InputMethodManager) page.getContext()
                                    .getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (keyboard != null) keyboard.hideSoftInputFromWindow(page.getWindowToken(), 0);
                });
            }
            @Override public void onViewDetachedFromWindow(View view) { }
        });
    }
}
