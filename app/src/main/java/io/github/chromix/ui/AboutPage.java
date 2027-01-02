package io.github.chromix.ui;





import io.github.chromix.BuildConfig;
import io.github.chromix.R;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.OpenSourceLicenses;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Full-width Material 3 About and Open-Source Licenses screens for the chromix app. */
public final class AboutPage {
    private static final int ICON_BACK = 0;
    private static final int ICON_CODE = 1;
    private static final int ICON_COPYRIGHT = 2;
    private static final int ICON_UPDATE = 3;
    private static final int ICON_CHEVRON = 4;
    private static final int ICON_CHEVRON_DOWN = 5;
    private static final int ICON_CHEVRON_UP = 6;
    public static final int GLYPH_EYE_OFF = 7;
    public static final int GLYPH_COPY = 8;
    public static final int GLYPH_INFO = 9;
    public static final int GLYPH_SETTINGS = 10;

    private static final String TAG_CHEVRON = "chromix_chevron";

    private AboutPage() { }

    public static View chevronView(Context context, int tint) {
        ImageView view = new ImageView(context);
        ChromeUiIcon icon = new ChromeUiIcon(context, Icon.CHEVRON_END, 20);
        icon.setTintList(ColorStateList.valueOf(tint));
        view.setImageDrawable(icon);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setTag(TAG_CHEVRON);
        return view;
    }

    /** Load the app's launcher icon with system icon masking, falling back to a rounded local mipmap. */
    public static ImageView appIconView(Activity activity, int sizeDp) {
        ImageView view = new ImageView(activity);
        android.graphics.drawable.Drawable icon = null;
        try {
            icon = activity.getApplicationInfo().loadIcon(activity.getPackageManager());
        } catch (RuntimeException ignored) { }
        if (icon != null) {
            view.setImageDrawable(icon);
        } else {
            view.setImageResource(R.mipmap.ic_launcher);
        }
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (icon == null || icon instanceof android.graphics.drawable.AdaptiveIconDrawable) {
            final float radius = dp(activity, sizeDp) * 0.22f;
            view.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View v, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
                }
            });
            view.setClipToOutline(true);
        }
        return view;
    }

    public static GradientDrawable heroCardBackground(Context context, int baseColor, int tintColor,
                                                      boolean dark, int radiusDp) {
        int topColor = blendColor(baseColor, tintColor, dark ? 0.16f : 0.10f);
        int bottomColor = blendColor(baseColor, tintColor, dark ? 0.32f : 0.22f);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{topColor, bottomColor});
        bg.setCornerRadius(dp(context, radiusDp));
        return bg;
    }

    public static View buildAboutScreen(Activity activity, Runnable openLicenses) {
        int bg = activity.getColor(R.color.home_background);
        int cardBg = activity.getColor(R.color.home_panel);
        int accent = activity.getColor(R.color.home_accent);
        boolean dark = NativeUi.dark(activity);
        int textPrimary = NativeUi.color(activity, android.R.attr.textColorPrimary);
        int textSecondary = NativeUi.color(activity, android.R.attr.textColorSecondary);

        ScrollView scroll = createFullWidthScroll(activity, bg);
        LinearLayout root = createPageColumn(activity);
        scroll.addView(root, readablePageParams(activity));

        addTopHeader(root, activity, activity.getString(R.string.about), cardBg, textPrimary);

        // Hero card: subtle tinted gradient + centered app icon, name, and version.
        LinearLayout hero = column(activity);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(dp(activity, 24), dp(activity, 28), dp(activity, 24), dp(activity, 28));
        hero.setBackground(heroCardBackground(activity, cardBg, accent, dark, 24));
        LinearLayout.LayoutParams heroLp = matchWrap();
        heroLp.topMargin = dp(activity, 18);
        root.addView(hero, heroLp);

        ImageView iconView = appIconView(activity, 64);
        hero.addView(iconView, new LinearLayout.LayoutParams(dp(activity, 64), dp(activity, 64)));

        TextView appTitle = new TextView(activity);
        appTitle.setText("chromix");
        appTitle.setTextSize(22);
        appTitle.setTextColor(textPrimary);
        appTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        appTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(activity, 14);
        hero.addView(appTitle, titleLp);

        TextView versionText = new TextView(activity);
        String channel = BuildConfig.DEBUG ? activity.getString(R.string.debug_label_text) : activity.getString(R.string.release_label);
        versionText.setText(channel + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")");
        versionText.setTextSize(14);
        versionText.setTextColor(textSecondary);
        versionText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        verLp.topMargin = dp(activity, 6);
        hero.addView(versionText, verLp);

        LinearLayout card = column(activity);
        card.setBackground(NativeUi.shape(activity, cardBg, 20));
        card.setClipToOutline(true);

        int dividerColor = NativeUi.divider(activity);
        addActionRow(card, activity, ICON_CODE, activity.getString(R.string.source_code), "",
                textPrimary, textSecondary, () -> openUrl(activity, OpenSourceLicenses.REPO_URL));
        addDivider(card, activity, dividerColor);
        addActionRow(card, activity, ICON_COPYRIGHT, activity.getString(R.string.licenses), "",
                textPrimary, textSecondary, openLicenses);
        addDivider(card, activity, dividerColor);
        addActionRow(card, activity, ICON_UPDATE, activity.getString(R.string.get_updates), "",
                textPrimary, textSecondary, () -> openUrl(activity, OpenSourceLicenses.RELEASES_URL));
        LinearLayout.LayoutParams cardLp = matchWrap();
        cardLp.topMargin = dp(activity, 18);
        root.addView(card, cardLp);

        return scroll;
    }

    public static View buildLicensesScreen(Activity activity) {
        int bg = activity.getColor(R.color.home_background);
        int cardBg = activity.getColor(R.color.home_panel);
        int accent = activity.getColor(R.color.home_accent);
        boolean dark = NativeUi.dark(activity);
        int textPrimary = NativeUi.color(activity, android.R.attr.textColorPrimary);
        int textSecondary = NativeUi.color(activity, android.R.attr.textColorSecondary);
        int dividerColor = NativeUi.divider(activity);
        int badgeBg = blendColor(cardBg, accent, dark ? 0.22f : 0.14f);
        int expandedBg = blendColor(cardBg, bg, dark ? 0.45f : 0.35f);

        ScrollView scroll = createFullWidthScroll(activity, bg);
        LinearLayout root = createPageColumn(activity);
        scroll.addView(root, readablePageParams(activity));

        addTopHeader(root, activity, activity.getString(R.string.licenses), cardBg, textPrimary);

        TextView intro = new TextView(activity);
        intro.setText(activity.getString(R.string.chromix_is_licensed_under_the_gnu_gpl_v3));
        intro.setTextSize(13);
        intro.setTextColor(textSecondary);
        LinearLayout.LayoutParams introLp = matchWrap();
        introLp.topMargin = dp(activity, 14);
        introLp.bottomMargin = dp(activity, 14);
        intro.setPadding(dp(activity, 4), 0, dp(activity, 4), 0);
        root.addView(intro, introLp);

        LinearLayout listCard = column(activity);
        listCard.setBackground(NativeUi.shape(activity, cardBg, 20));
        listCard.setClipToOutline(true);
        root.addView(listCard, matchWrap());

        for (int i = 0; i < OpenSourceLicenses.ENTRIES.size(); i++) {
            if (i > 0) addDivider(listCard, activity, dividerColor);
            OpenSourceLicenses.Entry entry = OpenSourceLicenses.ENTRIES.get(i);
            listCard.addView(buildExpandableLicenseItem(
                    activity, entry, textPrimary, textSecondary, accent, badgeBg, expandedBg, dividerColor
            ), matchWrap());
        }

        return scroll;
    }

    private static View buildExpandableLicenseItem(Activity activity, OpenSourceLicenses.Entry entry,
                                                   int textPrimary, int textSecondary, int accent,
                                                   int badgeBg, int expandedBg, int dividerColor) {
        LinearLayout container = column(activity);

        LinearLayout header = column(activity);
        header.setPadding(dp(activity, 18), dp(activity, 14), dp(activity, 16), dp(activity, 14));
        header.setClickable(true);
        header.setFocusable(true);
        NativeUi.selectable(header, 0);

        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(topRow, matchWrap());

        TextView name = new TextView(activity);
        name.setText(entry.name());
        name.setTextSize(16);
        name.setTextColor(textPrimary);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        topRow.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(activity);
        badge.setText(entry.license());
        badge.setTextSize(12);
        badge.setTextColor(accent);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        badge.setPadding(dp(activity, 8), dp(activity, 3), dp(activity, 8), dp(activity, 3));
        badge.setBackground(NativeUi.shape(activity, badgeBg, 99));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.setMarginStart(dp(activity, 8));
        topRow.addView(badge, badgeLp);

        VectorGlyphView indicator = new VectorGlyphView(activity, ICON_CHEVRON_DOWN, textSecondary);
        LinearLayout.LayoutParams indLp = new LinearLayout.LayoutParams(dp(activity, 20), dp(activity, 20));
        indLp.setMarginStart(dp(activity, 8));
        topRow.addView(indicator, indLp);

        TextView meta = new TextView(activity);
        meta.setText(entry.author(activity.getResources()) + " · " + activity.getString(entry.description()));
        meta.setTextSize(13);
        meta.setTextColor(textSecondary);
        LinearLayout.LayoutParams metaLp = matchWrap();
        metaLp.topMargin = dp(activity, 4);
        header.addView(meta, metaLp);

        container.addView(header, matchWrap());

        // Expandable detail panel (lazy-loaded on first tap so initial scroll stays instant).
        LinearLayout details = column(activity);
        details.setVisibility(View.GONE);
        details.setBackgroundColor(expandedBg);
        details.setPadding(dp(activity, 18), dp(activity, 12), dp(activity, 18), dp(activity, 14));

        addDivider(details, activity, dividerColor);

        TextView licenseText = new TextView(activity);
        licenseText.setTextSize(11.5f);
        licenseText.setTypeface(Typeface.MONOSPACE);
        licenseText.setTextColor(textPrimary);
        licenseText.setTextIsSelectable(true);
        licenseText.setHorizontallyScrolling(false);
        LinearLayout.LayoutParams bodyLp = matchWrap();
        bodyLp.topMargin = dp(activity, 10);
        details.addView(licenseText, bodyLp);

        if (entry.url() != null && !entry.url().isEmpty()) {
            TextView link = new TextView(activity);
            link.setText(activity.getString(R.string.project_website) + entry.url());
            link.setTextSize(13);
            link.setTextColor(accent);
            link.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            link.setGravity(Gravity.CENTER_VERTICAL);
            link.setMinHeight(dp(activity, 48));
            link.setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 4), dp(activity, 8));
            link.setClickable(true);
            link.setFocusable(true);
            NativeUi.selectable(link, 8);
            link.setOnClickListener(v -> openUrl(activity, entry.url()));
            LinearLayout.LayoutParams linkLp = matchWrap();
            linkLp.topMargin = dp(activity, 4);
            details.addView(link, linkLp);
        }

        container.addView(details, matchWrap());

        final boolean[] loaded = {false};
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            header.setStateDescription(activity.getString(R.string.collapsed));
        }
        header.setOnClickListener(v -> {
            boolean expanding = details.getVisibility() != View.VISIBLE;
            if (expanding && !loaded[0]) {
                licenseText.setText(OpenSourceLicenses.readLicenseText(activity.getResources(), entry));
                loaded[0] = true;
            }
            details.setVisibility(expanding ? View.VISIBLE : View.GONE);
            indicator.setIconType(expanding ? ICON_CHEVRON_UP : ICON_CHEVRON_DOWN);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                header.setStateDescription(expanding ? activity.getString(R.string.expanded) : activity.getString(R.string.collapsed));
            }
        });

        return container;
    }

    private static ScrollView createFullWidthScroll(Activity activity, int backgroundColor) {
        ScrollView scroll = new ScrollView(activity);
        scroll.setBackgroundColor(backgroundColor);
        scroll.setFillViewport(true);
        NativeUi.applySystemBarInsets(scroll);
        scroll.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return scroll;
    }

    private static LinearLayout createPageColumn(Activity activity) {
        LinearLayout root = NativeUi.maxWidthColumn(activity, 600);
        root.setPadding(dp(activity, 20), dp(activity, 16), dp(activity, 20), dp(activity, 32));
        return root;
    }

    private static FrameLayout.LayoutParams readablePageParams(Activity activity) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        return lp;
    }

    private static void addTopHeader(LinearLayout parent, Activity activity, String titleText,
                                     int backButtonBg, int textPrimary) {
        FrameLayout backButton = new FrameLayout(activity);
        backButton.setBackground(NativeUi.shape(activity, backButtonBg, 99));
        backButton.setClipToOutline(true);
        backButton.setClickable(true);
        backButton.setFocusable(true);
        backButton.setContentDescription(activity.getString(R.string.back));
        NativeUi.selectable(backButton, 99);
        backButton.setOnClickListener(v -> activity.finish());

        VectorGlyphView arrow = new VectorGlyphView(activity, ICON_BACK, textPrimary);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams arrowLp = new FrameLayout.LayoutParams(dp(activity, 22), dp(activity, 22));
        arrowLp.gravity = Gravity.CENTER;
        backButton.addView(arrow, arrowLp);

        parent.addView(backButton, new LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48)));

        TextView heading = new TextView(activity);
        heading.setText(titleText);
        heading.setTextSize(30);
        heading.setTextColor(textPrimary);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setAccessibilityHeading(true);
        LinearLayout.LayoutParams headingLp = matchWrap();
        headingLp.topMargin = dp(activity, 16);
        headingLp.setMarginStart(dp(activity, 4));
        parent.addView(heading, headingLp);
    }

    static void openUrl(Activity activity, String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            if (ChromixPolicy.isBrowser(activity.getPackageName())) {
                intent.setPackage(activity.getPackageName());
            }
            activity.startActivity(intent);
        } catch (RuntimeException failure) {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (RuntimeException fallbackFailure) {
                NativeUi.snackbar(activity.getWindow().getDecorView(), activity.getString(R.string.could_not_open_link) + url, null, null);
            }
        }
    }

    private static void addActionRow(LinearLayout parent, Context ctx, int iconType, String titleText,
                                     String subtitleText, int textPrimary, int textSecondary, Runnable onClick) {
        parent.addView(actionRow(ctx, iconType, titleText, subtitleText, textPrimary, textSecondary,
                chevronView(ctx, textSecondary), onClick), matchWrap());
    }

    /** Shared two-line Material 3 action row with leading vector glyph and optional trailing view. */
    public static LinearLayout actionRow(Context ctx, int glyph, String titleText, String subtitleText,
                                         int textPrimary, int textSecondary, View trailing, Runnable onClick) {
        boolean hasSubtitle = subtitleText != null && !subtitleText.isEmpty();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, hasSubtitle ? 68 : 56));
        row.setPadding(dp(ctx, 18), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14));
        row.setClickable(true);
        row.setFocusable(true);
        NativeUi.selectable(row, 0);
        row.setOnClickListener(v -> onClick.run());

        View icon = new VectorGlyphView(ctx, glyph, textSecondary);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 24), dp(ctx, 24));
        iconLp.setMarginEnd(dp(ctx, 16));
        row.addView(icon, iconLp);

        LinearLayout textCol = column(ctx);
        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = new TextView(ctx);
        title.setText(titleText);
        title.setTextSize(16);
        title.setTextColor(textPrimary);
        textCol.addView(title, matchWrap());

        if (hasSubtitle) {
            TextView subtitle = new TextView(ctx);
            subtitle.setText(subtitleText);
            subtitle.setTextSize(13);
            subtitle.setTextColor(textSecondary);
            LinearLayout.LayoutParams subLp = matchWrap();
            subLp.topMargin = dp(ctx, 3);
            textCol.addView(subtitle, subLp);
        }

        if (trailing != null) {
            LinearLayout.LayoutParams trailLp;
            if (trailing instanceof VectorGlyphView || TAG_CHEVRON.equals(trailing.getTag())) {
                trailLp = new LinearLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20));
                trailLp.setMarginStart(dp(ctx, 10));
            } else {
                trailLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                trailLp.setMarginStart(dp(ctx, 12));
            }
            row.addView(trailing, trailLp);
        }
        return row;
    }

    public static LinearLayout toggleRow(Context context, int glyph, String title, String summary,
                                         int primary, int secondary, android.widget.CompoundButton toggle) {
        LinearLayout row = actionRow(context, glyph, title, summary, primary, secondary, toggle, toggle::toggle);
        row.setContentDescription(summary == null || summary.isEmpty() ? title : title + "\n" + summary);
        for (int i = 0; i < row.getChildCount(); i++) {
            row.getChildAt(i).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        NativeUi.makeCheckable(row, toggle);
        return row;
    }

    /** Thin horizontal separator inside a grouped settings card. */
    public static void addDivider(LinearLayout parent, Context ctx, int color) {
        View line = new View(ctx);
        line.setBackgroundColor(color);
        parent.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(ctx, 1) / 2)));
    }

    private static int blendColor(int base, int overlay, float ratio) {
        float inv = 1f - ratio;
        int r = Math.round(Color.red(base) * inv + Color.red(overlay) * ratio);
        int g = Math.round(Color.green(base) * inv + Color.green(overlay) * ratio);
        int b = Math.round(Color.blue(base) * inv + Color.blue(overlay) * ratio);
        return Color.argb(255, r, g, b);
    }

    private static LinearLayout column(Context ctx) {
        LinearLayout layout = new LinearLayout(ctx);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static int dp(Context ctx, int value) {
        return NativeUi.dp(ctx, value);
    }

    /** Crisp programmatic Material vector glyphs. */
    private static final class VectorGlyphView extends View {
        private int type;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        VectorGlyphView(Context context, int type, int tint) {
            super(context);
            this.type = type;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            stroke.setColor(tint);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
        }

        void setIconType(int nextType) {
            if (this.type != nextType) {
                this.type = nextType;
                invalidate();
            }
        }

        void setTint(int tint) {
            if (stroke.getColor() != tint) {
                stroke.setColor(tint);
                invalidate();
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float s = Math.min(w, h);
            stroke.setStrokeWidth(s * 0.085f);
            path.reset();
            switch (type) {
                case ICON_BACK -> {
                    path.moveTo(w * 0.80f, h * 0.50f);
                    path.lineTo(w * 0.22f, h * 0.50f);
                    path.moveTo(w * 0.48f, h * 0.24f);
                    path.lineTo(w * 0.22f, h * 0.50f);
                    path.lineTo(w * 0.48f, h * 0.76f);
                    canvas.drawPath(path, stroke);
                }
                case ICON_CODE -> {
                    path.moveTo(w * 0.36f, h * 0.28f);
                    path.lineTo(w * 0.14f, h * 0.50f);
                    path.lineTo(w * 0.36f, h * 0.72f);
                    path.moveTo(w * 0.64f, h * 0.28f);
                    path.lineTo(w * 0.86f, h * 0.50f);
                    path.lineTo(w * 0.64f, h * 0.72f);
                    canvas.drawPath(path, stroke);
                }
                case ICON_COPYRIGHT -> {
                    canvas.drawCircle(w * 0.5f, h * 0.5f, s * 0.40f, stroke);
                    float r = s * 0.19f;
                    rect.set(w * 0.5f - r, h * 0.5f - r, w * 0.5f + r, h * 0.5f + r);
                    canvas.drawArc(rect, 40f, 280f, false, stroke);
                }
                case ICON_UPDATE -> {
                    rect.set(w * 0.24f, h * 0.12f, w * 0.76f, h * 0.88f);
                    canvas.drawRoundRect(rect, s * 0.10f, s * 0.10f, stroke);
                    path.moveTo(w * 0.50f, h * 0.32f);
                    path.lineTo(w * 0.50f, h * 0.66f);
                    path.moveTo(w * 0.37f, h * 0.53f);
                    path.lineTo(w * 0.50f, h * 0.66f);
                    path.lineTo(w * 0.63f, h * 0.53f);
                    canvas.drawPath(path, stroke);
                }
                case ICON_CHEVRON -> {
                    path.moveTo(w * 0.38f, h * 0.26f);
                    path.lineTo(w * 0.64f, h * 0.50f);
                    path.lineTo(w * 0.38f, h * 0.74f);
                    canvas.drawPath(path, stroke);
                }
                case ICON_CHEVRON_DOWN -> {
                    path.moveTo(w * 0.26f, h * 0.38f);
                    path.lineTo(w * 0.50f, h * 0.64f);
                    path.lineTo(w * 0.74f, h * 0.38f);
                    canvas.drawPath(path, stroke);
                }
                case ICON_CHEVRON_UP -> {
                    path.moveTo(w * 0.26f, h * 0.62f);
                    path.lineTo(w * 0.50f, h * 0.36f);
                    path.lineTo(w * 0.74f, h * 0.62f);
                    canvas.drawPath(path, stroke);
                }
                case GLYPH_EYE_OFF -> {
                    path.moveTo(w * 0.14f, h * 0.50f);
                    path.quadTo(w * 0.50f, h * 0.20f, w * 0.86f, h * 0.50f);
                    path.quadTo(w * 0.50f, h * 0.80f, w * 0.14f, h * 0.50f);
                    canvas.drawPath(path, stroke);
                    canvas.drawCircle(w * 0.50f, h * 0.50f, s * 0.11f, stroke);
                    path.reset();
                    path.moveTo(w * 0.20f, h * 0.20f);
                    path.lineTo(w * 0.80f, h * 0.80f);
                    canvas.drawPath(path, stroke);
                }
                case GLYPH_COPY -> {
                    rect.set(w * 0.34f, h * 0.30f, w * 0.82f, h * 0.84f);
                    canvas.drawRoundRect(rect, s * 0.08f, s * 0.08f, stroke);
                    path.moveTo(w * 0.22f, h * 0.68f);
                    path.lineTo(w * 0.22f, h * 0.22f);
                    path.quadTo(w * 0.22f, h * 0.16f, w * 0.28f, h * 0.16f);
                    path.lineTo(w * 0.68f, h * 0.16f);
                    canvas.drawPath(path, stroke);
                }
                case GLYPH_INFO -> {
                    canvas.drawCircle(w * 0.50f, h * 0.50f, s * 0.38f, stroke);
                    path.moveTo(w * 0.50f, h * 0.45f);
                    path.lineTo(w * 0.50f, h * 0.68f);
                    canvas.drawPath(path, stroke);
                    stroke.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(w * 0.50f, h * 0.32f, s * 0.045f, stroke);
                    stroke.setStyle(Paint.Style.STROKE);
                }
                case GLYPH_SETTINGS -> {
                    float r = s * 0.09f;
                    // Top slider
                    path.moveTo(w * 0.16f, h * 0.28f);
                    path.lineTo(w * 0.36f - r, h * 0.28f);
                    path.moveTo(w * 0.36f + r, h * 0.28f);
                    path.lineTo(w * 0.84f, h * 0.28f);
                    // Middle slider
                    path.moveTo(w * 0.16f, h * 0.50f);
                    path.lineTo(w * 0.64f - r, h * 0.50f);
                    path.moveTo(w * 0.64f + r, h * 0.50f);
                    path.lineTo(w * 0.84f, h * 0.50f);
                    // Bottom slider
                    path.moveTo(w * 0.16f, h * 0.72f);
                    path.lineTo(w * 0.42f - r, h * 0.72f);
                    path.moveTo(w * 0.42f + r, h * 0.72f);
                    path.lineTo(w * 0.84f, h * 0.72f);
                    canvas.drawPath(path, stroke);
                    canvas.drawCircle(w * 0.36f, h * 0.28f, r, stroke);
                    canvas.drawCircle(w * 0.64f, h * 0.50f, r, stroke);
                    canvas.drawCircle(w * 0.42f, h * 0.72f, r, stroke);
                }
                default -> { }
            }
        }
    }
}
