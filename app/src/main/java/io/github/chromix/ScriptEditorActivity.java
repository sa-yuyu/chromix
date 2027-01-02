// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix;

import io.github.chromix.ui.Icon;
import io.github.chromix.ui.NativeUi;
import io.github.chromix.script.ScriptEditorBridge;
import io.github.chromix.script.ScriptDraft;
import io.github.chromix.script.UserScript;
import io.github.chromix.script.UserscriptLanguage;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.ReloadWorkers;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.IOException;

import io.github.rosemoe.sora.event.ContentChangeEvent;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.SymbolInputView;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;
import io.github.rosemoe.sora.widget.schemes.SchemeGitHub;
import io.github.rosemoe.sora.widget.schemes.SchemeVS2019;

/**
 * Standalone Sora Editor Activity hosted inside the module's own process so Chrome's
 * SettingsActivity never mixes third-party editor resources or androidx classes.
 */
public final class ScriptEditorActivity extends Activity {
    public static final String EXTRA_BRIDGE_BUNDLE = "bridge_bundle";
    public static final String EXTRA_BRIDGE_KEY = "io";
    public static final String EXTRA_LOCALES = "locales";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_DARK = "dark";
    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_FALLBACK_SOURCE = "fallback_source";
    public static final String RESULT_SAVED_INLINE = "saved_inline";
    public static final String EXTRA_RETRY = "retry";
    private static final String STATE_DRAFT = "editor_draft";
    private ScriptDraft session;

    private IBinder bridge;
    private String token = "";
    private EditorState state;
    private int cleanLength = -1;
    private EditorValidation validation;
    private EditorToolbar toolbar;
    private TextView errorBanner;
    private boolean dark;
    private Context themeCtx;
    private CodeEditor editor;
    private OnBackInvokedCallback backCallback;
    private boolean closeAfterLoad, saving;
    private long editVersion;
    private Dialog discardDialog;
    // A recreated Activity must read after the previous Activity's queued save.
    private static final java.util.concurrent.ExecutorService FILES =
            java.util.concurrent.Executors.newSingleThreadExecutor(ReloadWorkers.named("Script-editor-files"));
    private Context strings;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String caller = getCallingPackage();
        if (!ChromixPolicy.isBrowser(caller) && !BuildConfig.APPLICATION_ID.equals(caller)) {
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        Intent intent = getIntent();
        strings = this;
        String tags = intent.getStringExtra(EXTRA_LOCALES);
        if (tags != null && !tags.isEmpty()) {
            android.content.res.Configuration config = new android.content.res.Configuration();
            config.setLocales(android.os.LocaleList.forLanguageTags(tags));
            strings = createConfigurationContext(config);
        }
        dark = intent.getBooleanExtra(EXTRA_DARK, NativeUi.dark(this));
        themeCtx = NativeUi.themedSettingsContext(this, dark);
        token = intent.getStringExtra(EXTRA_TOKEN);
        if (token == null) token = "";
        setResult(RESULT_CANCELED, new Intent().putExtra(EXTRA_TOKEN, token));
        Bundle bridgeBundle = intent.getBundleExtra(EXTRA_BRIDGE_BUNDLE);
        bridge = bridgeBundle == null ? null : bridgeBundle.getBinder(EXTRA_BRIDGE_KEY);
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::confirmClose;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }

        String saved = savedInstanceState == null ? null : savedInstanceState.getString(STATE_DRAFT);
        if (saved != null) session = new ScriptDraft(this, saved);
        ScriptDraft cached = session;
        showLoadingUi();
        applyWindowColors();
        final IBinder binder = bridge;
        final String fallback = intent.getStringExtra(EXTRA_FALLBACK_SOURCE);
        final String title = intent.getStringExtra(EXTRA_TITLE);
        FILES.execute(() -> {
            try {
                String loaded = cached != null && cached.contentFile().isFile() ? cached.read()
                        : binder != null ? ScriptEditorBridge.read(binder) : fallback == null ? "" : fallback;
                String original = cached != null && cached.hasOriginal() ? cached.original() : loaded;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    boolean retry = intent.getBooleanExtra(EXTRA_RETRY, false);
                    cleanLength = retry ? -1 : original.length();
                    state = new EditorState(original, retry);
                    finishCreate(title, loaded);
                    if (closeAfterLoad) confirmClose();
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, strings.getString(R.string.read_failed, failure.getMessage()), Toast.LENGTH_LONG).show();
                    finish();
                });
            }
        });
    }

    private void showLoadingUi() {
        TextView loading = new TextView(themeCtx);
        loading.setText(strings.getString(R.string.loading_script));
        loading.setGravity(Gravity.CENTER);
        loading.setTextSize(15);
        loading.setBackgroundColor(NativeUi.panelSurface(themeCtx));
        loading.setTextColor(NativeUi.color(themeCtx, android.R.attr.textColorSecondary));
        NativeUi.applySystemBarInsets(loading);
        setContentView(loading);
    }

    private void finishCreate(String title, String loaded) {
        buildUi(title, loaded);
        applyWindowColors();
    }

    private void applyWindowColors() {
        Window window = getWindow();
        if (window == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
        } else {
            @SuppressWarnings("deprecation")
            int layoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            @SuppressWarnings("deprecation")
            int current = window.getDecorView().getSystemUiVisibility();
            @SuppressWarnings("deprecation")
            int updated = current | layoutFlags;
            window.getDecorView().setSystemUiVisibility(updated);
        }
        if (Build.VERSION.SDK_INT < 35) {
            setLegacyBarColors(window);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.getDecorView(); // ensure DecorView is installed before getInsetsController()
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(dark ? 0 : mask, mask);
            }
        } else {
            View decor = window.getDecorView();
            @SuppressWarnings("deprecation")
            int mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            @SuppressWarnings("deprecation")
            int current = decor.getSystemUiVisibility();
            @SuppressWarnings("deprecation")
            int updated = dark ? (current & ~mask) : (current | mask);
            decor.setSystemUiVisibility(updated);
        }
    }

    @SuppressWarnings("deprecation")
    private static void setLegacyBarColors(Window window) {
        window.setStatusBarColor(android.graphics.Color.TRANSPARENT);
        window.setNavigationBarColor(android.graphics.Color.TRANSPARENT);
    }

    private void buildUi(String title, String source) {
        int bg = NativeUi.panelSurface(themeCtx);
        int barBg = NativeUi.surfaceContainer(themeCtx);
        int fg = NativeUi.color(themeCtx, android.R.attr.textColorPrimary);
        int fgSub = NativeUi.color(themeCtx, android.R.attr.textColorSecondary);
        int accent = NativeUi.accent(themeCtx);
        int dividerColor = NativeUi.divider(themeCtx);
        int inputBg = bg;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);

        LinearLayout topChrome = new LinearLayout(this);
        topChrome.setOrientation(LinearLayout.VERTICAL);
        topChrome.setBackgroundColor(barBg);
        root.addView(topChrome, new LinearLayout.LayoutParams(-1, -2));

        editor = new CodeEditor(this);
        EditorControls controls = new EditorControls(this);
        EditorSearch search = new EditorSearch(this, strings, editor, controls);
        toolbar = new EditorToolbar(this, themeCtx, strings, editor, controls);
        toolbar.addTo(topChrome, title, state, cleanLength, this::confirmClose, this::saveAndFinish,
                search::toggleSearch, barBg, fg, fgSub, accent);
        search.addTo(topChrome, barBg, fg, fgSub, accent, inputBg, dividerColor);

        // Error banner (shown when metadata/parse check fails)
        errorBanner = new TextView(this);
        errorBanner.setTextSize(13);
        errorBanner.setTextColor(NativeUi.onErrorContainer(themeCtx));
        errorBanner.setBackgroundColor(NativeUi.errorContainer(themeCtx));
        errorBanner.setPadding(dp(16), dp(10), dp(16), dp(10));
        errorBanner.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        errorBanner.setVisibility(View.GONE);
        root.addView(errorBanner, new LinearLayout.LayoutParams(-1, -2));

        View topDivider = new View(this);
        topDivider.setBackgroundColor(dividerColor);
        root.addView(topDivider, new LinearLayout.LayoutParams(-1, 1));

        editor.setSaveEnabled(false);
        editor.setTypefaceText(Typeface.MONOSPACE);
        editor.setTextSize(13f);
        editor.setLineNumberEnabled(true);
        editor.setPinLineNumber(true);
        editor.setWordwrap(state.wordWrap);
        editor.setColorScheme(buildColorScheme());
        editor.setEditorLanguage(new UserscriptLanguage());
        editor.setText(source);
        LinearLayout.LayoutParams editorLp = new LinearLayout.LayoutParams(-1, 0, 1);
        root.addView(editor, editorLp);

        View bottomDivider = new View(this);
        bottomDivider.setBackgroundColor(dividerColor);
        root.addView(bottomDivider, new LinearLayout.LayoutParams(-1, 1));

        // Bottom SymbolInputView bar (48dp min touch height, grows with large fonts)
        LinearLayout bottomChrome = new LinearLayout(this);
        bottomChrome.setOrientation(LinearLayout.VERTICAL);
        bottomChrome.setBackgroundColor(barBg);
        HorizontalScrollView symScroll = new HorizontalScrollView(this);
        symScroll.setHorizontalScrollBarEnabled(false);
        symScroll.setBackgroundColor(barBg);
        symScroll.setMinimumHeight(dp(48));
        SymbolInputView symbols = new SymbolInputView(this);
        symbols.bindEditor(editor);
        symbols.setTextColor(fg);
        symbols.setMinimumHeight(dp(48));
        symbols.addSymbols(
                new String[]{"Tab", "{", "}", "(", ")", "[", "]", "=>", ";", "'", "\"", "`", "=", "!", "&", "|", "/", "@", "$"},
                new String[]{"  ", "{}", "}", "()", ")", "[]", "]", " => ", ";", "'", "\"", "`", "=", "!", "&", "|", "/", "@", "$"}
        );
        symScroll.addView(symbols, new ViewGroup.LayoutParams(-2, ViewGroup.LayoutParams.WRAP_CONTENT));
        bottomChrome.addView(symScroll, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(bottomChrome, new LinearLayout.LayoutParams(-1, -2));

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int topL, topT, topR, botL, botR, botB, edL, edR;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets topBars = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                android.graphics.Insets botBars = insets.getInsets(
                        android.view.WindowInsets.Type.navigationBars()
                                | android.view.WindowInsets.Type.ime()
                                | android.view.WindowInsets.Type.displayCutout());
                topL = topBars.left; topT = topBars.top; topR = topBars.right;
                botL = botBars.left; botR = botBars.right; botB = botBars.bottom;
                edL = topBars.left; edR = topBars.right;
            } else {
                @SuppressWarnings("deprecation")
                int l = insets.getSystemWindowInsetLeft();
                @SuppressWarnings("deprecation")
                int t = insets.getSystemWindowInsetTop();
                @SuppressWarnings("deprecation")
                int r = insets.getSystemWindowInsetRight();
                @SuppressWarnings("deprecation")
                int b = insets.getSystemWindowInsetBottom();
                android.view.DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout != null) {
                    l = Math.max(l, cutout.getSafeInsetLeft());
                    t = Math.max(t, cutout.getSafeInsetTop());
                    r = Math.max(r, cutout.getSafeInsetRight());
                    b = Math.max(b, cutout.getSafeInsetBottom());
                }
                topL = l; topT = t; topR = r;
                botL = l; botR = r; botB = b;
                edL = l; edR = r;
            }
            topChrome.setPadding(topL, topT, topR, 0);
            errorBanner.setPadding(edL + dp(16), dp(10), edR + dp(16), dp(10));
            if (editorLp.leftMargin != edL || editorLp.rightMargin != edR) {
                editorLp.leftMargin = edL;
                editorLp.rightMargin = edR;
                editor.setLayoutParams(editorLp);
            }
            bottomChrome.setPadding(botL, 0, botR, botB);
            return insets;
        });
        root.requestApplyInsets();

        validation = new EditorValidation(this, strings, editor, errorBanner);
        editor.subscribeEvent(ContentChangeEvent.class, (event, unsubscribe) -> {
            toolbar.updateToolbarState();
            editVersion++;
            validation.changed();
        });
        toolbar.initializeToolbarState();
        validation.validateMetadataLive();
        setContentView(root);
    }

    private EditorColorScheme buildColorScheme() {
        EditorColorScheme scheme = dark ? new SchemeVS2019() : new SchemeGitHub();
        scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, NativeUi.panelSurface(themeCtx));
        scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, NativeUi.surfaceContainerLow(themeCtx));
        scheme.setColor(EditorColorScheme.CURRENT_LINE, NativeUi.surface(themeCtx));
        if (dark) {
            scheme.setColor(EditorColorScheme.ANNOTATION, 0xFFDCDCAA);
            scheme.setColor(EditorColorScheme.ATTRIBUTE_VALUE, 0xFF9CDCFE);
        } else {
            scheme.setColor(EditorColorScheme.ANNOTATION, 0xFF6F42C1);
            scheme.setColor(EditorColorScheme.ATTRIBUTE_VALUE, 0xFF005CC5);
        }
        return scheme;
    }

    private void saveAndFinish() {
        if (saving || isFinishing() || isDestroyed()) return;
        String content = editor.getText().toString();
        long version = editVersion;
        String request = token;
        IBinder target = bridge;
        saving = true;
        toolbar.saving(true);
        FILES.execute(() -> {
            Intent result = new Intent().putExtra(EXTRA_TOKEN, request);
            String error = null;
            try {
                UserScript.parse(content);
                try {
                    if (target != null) ScriptEditorBridge.write(target, content);
                    else if (content.length() <= 200_000) result.putExtra(RESULT_SAVED_INLINE, content);
                    else error = strings.getString(R.string.disconnected);
                } catch (IOException | RuntimeException failure) {
                    if (content.length() <= 200_000) result.putExtra(RESULT_SAVED_INLINE, content);
                    else error = strings.getString(R.string.write_failed, failure.getMessage());
                }
            } catch (Exception failure) {
                error = String.valueOf(failure.getMessage());
            }
            String message = error;
            runOnUiThread(() -> {
                saving = false;
                if (isFinishing() || isDestroyed() || !request.equals(token)) return;
                toolbar.saving(false);
                if (version != editVersion) return;
                if (message != null) {
                    errorBanner.setText(message);
                    errorBanner.setVisibility(View.VISIBLE);
                    return;
                }
                setResult(RESULT_OK, result);
                finish();
            });
        });
    }

    private void confirmClose() {
        if (discardDialog != null || isFinishing() || isDestroyed()) return;
        // Restored drafts and failed saves may already contain unsaved edits.
        if (editor == null && (session != null || getIntent().getBooleanExtra(EXTRA_RETRY, false))) {
            closeAfterLoad = true;
            return;
        }
        if (editor == null || !state.dirty(editor.getText().toString())) {
            finish();
            return;
        }
        Dialog dialog = new Dialog(themeCtx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(false);
        Context ctx = dialog.getContext();
        NativeUi material = new NativeUi();
        LinearLayout layout = NativeUi.dialogContainer(ctx);
        layout.addView(NativeUi.dialogHeroIcon(ctx, Icon.DELETE,
                NativeUi.errorContainer(ctx), NativeUi.onErrorContainer(ctx)));
        layout.addView(NativeUi.dialogTitle(ctx, strings.getString(R.string.discard_prompt), true),
                new LinearLayout.LayoutParams(-1, -2));
        LinearLayout actions = NativeUi.dialogActions(ctx, false);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(22);
        layout.addView(actions, actLp);

        Button keep = material.tonalButton(ctx);
        keep.setText(strings.getString(R.string.keep_editing));
        keep.setOnClickListener(v -> dialog.dismiss());
        actions.addView(keep, new LinearLayout.LayoutParams(-2, -2));

        Button discard = material.dangerButton(ctx);
        discard.setText(strings.getString(R.string.discard));
        discard.setOnClickListener(v -> {
            dialog.dismiss();
            finish();
        });
        actions.addView(discard, new LinearLayout.LayoutParams(-2, -2));

        dialog.setOnDismissListener(ignored -> { if (discardDialog == dialog) discardDialog = null; });
        if (NativeUi.presentDialog(this, dialog, layout, NativeUi.DIALOG_COMPACT)) discardDialog = dialog;
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        confirmClose();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (editor != null) {
            if (session == null) session = new ScriptDraft(this, java.util.UUID.randomUUID().toString());
            ScriptDraft target = session;
            EditorState saved = state;
            String content = editor.getText().toString();
            FILES.execute(() -> {
                try {
                    saved.saveDraft(target, content);
                } catch (IOException failure) {
                    runOnUiThread(() -> Toast.makeText(this, strings.getString(R.string.write_failed,
                            failure.getMessage()), Toast.LENGTH_LONG).show());
                }
            });
        }
        if (session != null) outState.putString(STATE_DRAFT, session.token);
    }

    @Override protected void onDestroy() {
        if (toolbar != null) toolbar.dismissDialogs();
        if (discardDialog != null) { discardDialog.dismiss(); discardDialog = null; }
        if (validation != null) validation.cancel();
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            backCallback = null;
        }
        if (isFinishing() && session != null) FILES.execute(session::delete);
        if (editor != null) editor.release();
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
