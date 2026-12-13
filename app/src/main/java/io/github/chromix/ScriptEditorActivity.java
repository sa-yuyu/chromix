// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix;




import io.github.chromix.ui.Icon;
import io.github.chromix.ui.NativeUi;
import io.github.chromix.script.ScriptEditorBridge;
import io.github.chromix.script.UserScript;
import io.github.chromix.script.UserscriptLanguage;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.ReloadWorkers;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import io.github.rosemoe.sora.event.ContentChangeEvent;
import io.github.rosemoe.sora.event.PublishSearchResultEvent;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.EditorSearcher;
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

    private IBinder bridge;
    private String token = "";
    private String originalSource = "";
    private boolean dark;
    private boolean wordWrap = true;
    private boolean searchCaseInsensitive = true;
    private boolean searchRegex;
    private CodeEditor editor;
    private Button undoBtn, redoBtn, wrapBtn;
    private LinearLayout searchBar;
    private EditText findInput, replaceInput;
    private TextView searchCount, errorBanner, subtitleView;
    private OnBackInvokedCallback backCallback;
    private java.util.concurrent.ExecutorService binderLoader;
    private final android.os.Handler uiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable liveValidate = this::validateMetadataLive;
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
        token = intent.getStringExtra(EXTRA_TOKEN);
        if (token == null) token = "";
        Bundle bridgeBundle = intent.getBundleExtra(EXTRA_BRIDGE_BUNDLE);
        bridge = bridgeBundle == null ? null : bridgeBundle.getBinder(EXTRA_BRIDGE_KEY);
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::confirmClose;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }

        File localCache = sessionCacheFile();
        if (savedInstanceState != null && localCache != null && localCache.isFile()) {
            try {
                String loaded = new String(Files.readAllBytes(localCache.toPath()), StandardCharsets.UTF_8);
                originalSource = savedInstanceState.getString("orig", loaded);
                finishCreate(intent.getStringExtra(EXTRA_TITLE), loaded);
            } catch (Exception failure) {
                Toast.makeText(this, strings.getString(R.string.read_failed, failure.getMessage()), Toast.LENGTH_LONG).show();
                setResult(RESULT_CANCELED);
                finish();
            }
            return;
        }

        if (bridge == null) {
            String fallback = intent.getStringExtra(EXTRA_FALLBACK_SOURCE);
            if (fallback == null) fallback = "";
            originalSource = fallback;
            finishCreate(intent.getStringExtra(EXTRA_TITLE), fallback);
            return;
        }

        showLoadingUi();
        applyWindowColors();
        final IBinder binder = bridge;
        final String fallback = intent.getStringExtra(EXTRA_FALLBACK_SOURCE);
        final String title = intent.getStringExtra(EXTRA_TITLE);
        binderLoader = java.util.concurrent.Executors.newSingleThreadExecutor(ReloadWorkers.named("Script-editor-load"));
        binderLoader.execute(() -> {
            try {
                String read = ScriptEditorBridge.read(binder);
                String loaded = read != null ? read : (fallback == null ? "" : fallback);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    originalSource = loaded;
                    finishCreate(title, loaded);
                });
            } catch (Exception failure) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, strings.getString(R.string.read_failed, failure.getMessage()), Toast.LENGTH_LONG).show();
                    setResult(RESULT_CANCELED);
                    finish();
                });
            }
        });
    }

    private void showLoadingUi() {
        TextView loading = new TextView(this);
        loading.setText(strings.getString(R.string.loading_script));
        loading.setGravity(Gravity.CENTER);
        loading.setTextSize(15);
        loading.setBackgroundColor(getColor(R.color.home_background));
        loading.setTextColor(NativeUi.color(this, android.R.attr.textColorSecondary));
        setContentView(loading);
    }

    private void finishCreate(String title, String loaded) {
        buildUi(title, loaded);
        applyWindowColors();
    }

    private void applyWindowColors() {
        Window window = getWindow();
        if (window == null) return;
        int barColor = getColor(R.color.home_panel);
        window.setStatusBarColor(barColor);
        window.setNavigationBarColor(barColor);
        if (Build.VERSION.SDK_INT >= 30) {
            window.getDecorView(); // ensure DecorView is installed before getInsetsController()
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(dark ? 0 : mask, mask);
            }
        }
    }

    private void buildUi(String title, String source) {
        int bg = getColor(R.color.home_background);
        int barBg = getColor(R.color.home_panel);
        int fg = NativeUi.color(this, android.R.attr.textColorPrimary);
        int fgSub = NativeUi.color(this, android.R.attr.textColorSecondary);
        int accent = getColor(R.color.home_accent);
        int onAccent = NativeUi.onAccent(this);
        int dividerColor = NativeUi.divider(this);
        int inputBg = bg;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        root.setFitsSystemWindows(true);

        // Top App Bar: Back + Title/Subtitle + primary Save CTA (full width for title, 48dp+ targets)
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(barBg);
        toolbar.setMinimumHeight(dp(56));
        toolbar.setPadding(dp(4), dp(4), dp(12), dp(4));
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));

        Button backBtn = toolbarButton(EditorIcon.BACK, strings.getString(R.string.back), fg, this::confirmClose);
        toolbar.addView(backBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setPadding(dp(6), 0, dp(8), 0);
        toolbar.addView(titleBox, new LinearLayout.LayoutParams(0, -2, 1));

        TextView titleView = new TextView(this);
        titleView.setText(TextUtils.isEmpty(title) ? strings.getString(R.string.edit_script) : title);
        titleView.setTextSize(17);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setTextColor(fg);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(titleView);

        subtitleView = new TextView(this);
        subtitleView.setTextSize(12);
        subtitleView.setTextColor(fgSub);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(subtitleView);

        Button saveBtn = new Button(this, null, android.R.attr.borderlessButtonStyle);
        saveBtn.setText(strings.getString(R.string.save));
        saveBtn.setAllCaps(false);
        saveBtn.setTextSize(14);
        saveBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        saveBtn.setTextColor(onAccent);
        android.graphics.drawable.RippleDrawable saveRipple = new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((onAccent & 0xffffff) | 0x24000000),
                roundRect(accent, 18), null);
        saveBtn.setBackground(new android.graphics.drawable.InsetDrawable(saveRipple, 0, dp(6), 0, dp(6)));
        saveBtn.setMinWidth(dp(68)); saveBtn.setMinimumWidth(dp(68));
        saveBtn.setMinHeight(dp(48)); saveBtn.setMinimumHeight(dp(48));
        saveBtn.setPadding(dp(18), 0, dp(18), 0);
        saveBtn.setOnClickListener(v -> saveAndFinish());
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(-2, -2);
        saveParams.setMarginStart(dp(4));
        toolbar.addView(saveBtn, saveParams);

        // Editor tools strip: spacious 48dp x 48dp targets without crowding the title
        LinearLayout actionStrip = new LinearLayout(this);
        actionStrip.setOrientation(LinearLayout.HORIZONTAL);
        actionStrip.setGravity(Gravity.CENTER_VERTICAL);
        actionStrip.setBackgroundColor(barBg);
        actionStrip.setPadding(dp(8), 0, dp(8), dp(2));
        root.addView(actionStrip, new LinearLayout.LayoutParams(-1, -2));

        undoBtn = toolbarButton(EditorIcon.UNDO, strings.getString(R.string.undo), fg, () -> { if (editor.canUndo()) editor.undo(); });
        redoBtn = toolbarButton(EditorIcon.REDO, strings.getString(R.string.redo), fg, () -> { if (editor.canRedo()) editor.redo(); });
        Button searchBtn = toolbarButton(EditorIcon.SEARCH, strings.getString(R.string.find_replace), fg, this::toggleSearch);
        wrapBtn = toolbarButton(EditorIcon.WRAP, strings.getString(R.string.wrap), fg, this::toggleWrap);
        Button jumpBtn = toolbarButton(EditorIcon.JUMP, strings.getString(R.string.jump_line), fg, this::promptJumpToLine);

        actionStrip.addView(undoBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
        actionStrip.addView(redoBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
        actionStrip.addView(searchBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
        actionStrip.addView(wrapBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
        actionStrip.addView(jumpBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));

        // Collapsible Find & Replace bar
        searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.VERTICAL);
        searchBar.setBackgroundColor(barBg);
        searchBar.setPadding(dp(10), dp(4), dp(10), dp(8));
        searchBar.setVisibility(View.GONE);
        root.addView(searchBar, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout findRow = new LinearLayout(this);
        findRow.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.addView(findRow, new LinearLayout.LayoutParams(-1, -2));

        findInput = compactInput(strings.getString(R.string.find_text), fg, fgSub, inputBg, dividerColor);
        findRow.addView(findInput, new LinearLayout.LayoutParams(0, -2, 1));

        searchCount = new TextView(this);
        searchCount.setTextSize(12);
        searchCount.setTextColor(fgSub);
        searchCount.setPadding(dp(6), 0, dp(6), 0);
        findRow.addView(searchCount);

        Button caseBtn = chipButton("Aa", strings.getString(R.string.match_case), fg, barBg, dividerColor);
        caseBtn.setOnClickListener(v -> {
            searchCaseInsensitive = !searchCaseInsensitive;
            caseBtn.setTextColor(searchCaseInsensitive ? fgSub : accent);
            triggerSearch();
        });
        caseBtn.setTextColor(fgSub);
        findRow.addView(caseBtn, chipParams());

        Button regexBtn = chipButton(".*", strings.getString(R.string.regex), fg, barBg, dividerColor);
        regexBtn.setOnClickListener(v -> {
            searchRegex = !searchRegex;
            regexBtn.setTextColor(searchRegex ? accent : fgSub);
            triggerSearch();
        });
        regexBtn.setTextColor(fgSub);
        findRow.addView(regexBtn, chipParams());

        findRow.addView(toolbarButton(EditorIcon.PREV, strings.getString(R.string.previous_match), fg, () -> { if (editor.getSearcher().hasQuery()) editor.getSearcher().gotoPrevious(); }),
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        findRow.addView(toolbarButton(EditorIcon.NEXT, strings.getString(R.string.next_match), fg, () -> { if (editor.getSearcher().hasQuery()) editor.getSearcher().gotoNext(); }),
                new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout replaceRow = new LinearLayout(this);
        replaceRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rrParams = new LinearLayout.LayoutParams(-1, -2);
        rrParams.topMargin = dp(6);
        searchBar.addView(replaceRow, rrParams);

        replaceInput = compactInput(strings.getString(R.string.replace_with), fg, fgSub, inputBg, dividerColor);
        replaceRow.addView(replaceInput, new LinearLayout.LayoutParams(0, -2, 1));

        Button replaceOne = chipButton(strings.getString(R.string.replace), strings.getString(R.string.replace_match), fg, barBg, dividerColor);
        replaceOne.setOnClickListener(v -> {
            if (editor.getSearcher().hasQuery()) editor.getSearcher().replaceCurrentMatch(replaceInput.getText().toString());
        });
        replaceRow.addView(replaceOne, chipParams());

        Button replaceAll = chipButton(strings.getString(R.string.all), strings.getString(R.string.replace_all), fg, barBg, dividerColor);
        replaceAll.setOnClickListener(v -> {
            if (editor.getSearcher().hasQuery()) editor.getSearcher().replaceAll(replaceInput.getText().toString());
        });
        replaceRow.addView(replaceAll, chipParams());

        // Error banner (shown when metadata/parse check fails)
        errorBanner = new TextView(this);
        errorBanner.setTextSize(13);
        errorBanner.setTextColor(NativeUi.onErrorContainer(this));
        errorBanner.setBackgroundColor(NativeUi.errorContainer(this));
        errorBanner.setPadding(dp(16), dp(10), dp(16), dp(10));
        errorBanner.setVisibility(View.GONE);
        root.addView(errorBanner, new LinearLayout.LayoutParams(-1, -2));

        View topDivider = new View(this);
        topDivider.setBackgroundColor(dividerColor);
        root.addView(topDivider, new LinearLayout.LayoutParams(-1, 1));

        // Sora CodeEditor
        editor = new CodeEditor(this);
        editor.setTypefaceText(Typeface.MONOSPACE);
        editor.setTextSize(13f);
        editor.setLineNumberEnabled(true);
        editor.setPinLineNumber(true);
        editor.setWordwrap(wordWrap);
        editor.setColorScheme(buildColorScheme());
        editor.setEditorLanguage(new UserscriptLanguage());
        editor.setText(source);
        root.addView(editor, new LinearLayout.LayoutParams(-1, 0, 1));

        View bottomDivider = new View(this);
        bottomDivider.setBackgroundColor(dividerColor);
        root.addView(bottomDivider, new LinearLayout.LayoutParams(-1, 1));

        // Bottom SymbolInputView bar (48dp touch height)
        HorizontalScrollView symScroll = new HorizontalScrollView(this);
        symScroll.setHorizontalScrollBarEnabled(false);
        symScroll.setBackgroundColor(barBg);
        SymbolInputView symbols = new SymbolInputView(this);
        symbols.bindEditor(editor);
        symbols.setTextColor(fg);
        symbols.addSymbols(
                new String[]{"Tab", "{", "}", "(", ")", "[", "]", "=>", ";", "'", "\"", "`", "=", "!", "&", "|", "/", "@", "$"},
                new String[]{"  ", "{}", "}", "()", ")", "[]", "]", " => ", ";", "'", "\"", "`", "=", "!", "&", "|", "/", "@", "$"}
        );
        symScroll.addView(symbols, new ViewGroup.LayoutParams(-2, dp(48)));
        root.addView(symScroll, new LinearLayout.LayoutParams(-1, dp(48)));

        findInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { triggerSearch(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        editor.subscribeEvent(ContentChangeEvent.class, (event, unsubscribe) -> {
            updateToolbarState();
            uiHandler.removeCallbacks(liveValidate);
            uiHandler.postDelayed(liveValidate, 500);
        });
        editor.subscribeEvent(PublishSearchResultEvent.class, (event, unsubscribe) -> updateSearchCount());

        updateToolbarState();
        validateMetadataLive();
        setContentView(root);
    }

    private void validateMetadataLive() {
        if (editor == null || errorBanner == null || isFinishing() || isDestroyed()) return;
        String content = editor.getText().toString();
        if (content.trim().isEmpty()) {
            errorBanner.setVisibility(View.GONE);
            return;
        }
        try {
            UserScript parsed = UserScript.parse(content);
            if (!parsed.limitations.isEmpty()) {
                errorBanner.setTextColor(NativeUi.warning(this));
                errorBanner.setBackgroundColor(NativeUi.warningContainer(this));
                errorBanner.setText(strings.getString(R.string.unsupported, String.join(", ", parsed.limitations)));
                errorBanner.setVisibility(View.VISIBLE);
            } else {
                errorBanner.setVisibility(View.GONE);
            }
        } catch (Exception failure) {
            errorBanner.setTextColor(NativeUi.onErrorContainer(this));
            errorBanner.setBackgroundColor(NativeUi.errorContainer(this));
            errorBanner.setText(strings.getString(R.string.metadata_error, failure.getMessage()));
            errorBanner.setVisibility(View.VISIBLE);
        }
    }

    private EditorColorScheme buildColorScheme() {
        EditorColorScheme scheme = dark ? new SchemeVS2019() : new SchemeGitHub();
        if (dark) {
            scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, 0xFF1E1E1E);
            scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, 0xFF1E1E1E);
            scheme.setColor(EditorColorScheme.CURRENT_LINE, 0xFF282A2E);
            scheme.setColor(EditorColorScheme.ANNOTATION, 0xFFDCDCAA);
            scheme.setColor(EditorColorScheme.ATTRIBUTE_VALUE, 0xFF9CDCFE);
        } else {
            scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, 0xFFFFFFFF);
            scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, 0xFFFAFBFD);
            scheme.setColor(EditorColorScheme.CURRENT_LINE, 0xFFF0F4FC);
            scheme.setColor(EditorColorScheme.ANNOTATION, 0xFF6F42C1);
            scheme.setColor(EditorColorScheme.ATTRIBUTE_VALUE, 0xFF005CC5);
        }
        return scheme;
    }

    private void updateToolbarState() {
        undoBtn.setEnabled(editor.canUndo());
        undoBtn.setAlpha(editor.canUndo() ? 1f : 0.35f);
        redoBtn.setEnabled(editor.canRedo());
        redoBtn.setAlpha(editor.canRedo() ? 1f : 0.35f);
        wrapBtn.setAlpha(wordWrap ? 1f : 0.45f);
        int lines = editor.getLineCount();
        int chars = editor.getText().length();
        boolean dirty = !editor.getText().toString().equals(originalSource);
        subtitleView.setText(strings.getString(dirty ? R.string.editor_modified : R.string.editor_status, lines, formatSize(chars)));
    }

    private String formatSize(int chars) {
        return chars >= 1024 ? String.format(java.util.Locale.ROOT, "%.1f KB", chars / 1024.0) : strings.getString(R.string.character_count, chars);
    }

    private void toggleSearch() {
        boolean show = searchBar.getVisibility() != View.VISIBLE;
        searchBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            findInput.requestFocus();
            triggerSearch();
        } else {
            editor.getSearcher().stopSearch();
            searchCount.setText("");
        }
    }

    private void toggleWrap() {
        wordWrap = !wordWrap;
        editor.setWordwrap(wordWrap);
        updateToolbarState();
        NativeUi.snackbar(editor, wordWrap ? strings.getString(R.string.wrap_on) : strings.getString(R.string.wrap_off), null, null);
    }

    private void triggerSearch() {
        String query = findInput.getText().toString();
        if (query.isEmpty()) {
            editor.getSearcher().stopSearch();
            searchCount.setText("");
            return;
        }
        try {
            int type = searchRegex ? EditorSearcher.SearchOptions.TYPE_REGULAR_EXPRESSION
                    : EditorSearcher.SearchOptions.TYPE_NORMAL;
            editor.getSearcher().search(query, new EditorSearcher.SearchOptions(type, searchCaseInsensitive));
        } catch (Exception invalidRegex) {
            searchCount.setText(strings.getString(R.string.invalid_regex));
        }
    }

    private void updateSearchCount() {
        EditorSearcher searcher = editor.getSearcher();
        if (!searcher.hasQuery()) {
            searchCount.setText("");
            return;
        }
        int total = searcher.getMatchedPositionCount();
        int idx = searcher.getCurrentMatchedPositionIndex();
        searchCount.setText(total == 0 ? "0/0" : (idx + 1) + "/" + total);
    }

    private void promptJumpToLine() {
        int lineCount = Math.max(1, editor.getLineCount());
        Dialog dialog = new Dialog(NativeUi.settingsContext(this));
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Context ctx = dialog.getContext();
        NativeUi material = new NativeUi();
        LinearLayout layout = NativeUi.dialogContainer(ctx);
        layout.addView(NativeUi.dialogTitle(ctx, strings.getString(R.string.jump_line), false), new LinearLayout.LayoutParams(-1, -2));

        NativeUi.OutlinedField lineField = material.outlinedField(
                ctx, strings.getString(R.string.line_number), "1 – " + lineCount, strings.getString(R.string.total_lines, lineCount), true, null, null);
        EditText input = lineField.input;
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO
                | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        LinearLayout.LayoutParams fieldLp = new LinearLayout.LayoutParams(-1, -2);
        fieldLp.topMargin = dp(14);
        layout.addView(lineField.root, fieldLp);

        Runnable submit = () -> {
            String raw = input.getText().toString().trim();
            try {
                int target = Integer.parseInt(raw);
                if (target < 1 || target > lineCount) {
                    lineField.setError(strings.getString(R.string.line_range, lineCount));
                    return;
                }
                dialog.dismiss();
                editor.jumpToLine(target - 1);
            } catch (NumberFormatException ignored) {
                lineField.setError(strings.getString(R.string.invalid_line));
            }
        };
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                submit.run();
                return true;
            }
            return false;
        });

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(20);
        layout.addView(actions, actLp);

        Button cancel = material.tonalButton(ctx);
        cancel.setText(strings.getString(R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, -2));

        Button go = material.button(ctx, true);
        go.setText(strings.getString(R.string.jump));
        go.setOnClickListener(v -> submit.run());
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(-2, -2);
        goLp.setMarginStart(dp(8));
        actions.addView(go, goLp);

        NativeUi.presentDialog(this, dialog, layout, NativeUi.DIALOG_COMPACT);
    }

    private void saveAndFinish() {
        String content = editor.getText().toString();
        try {
            UserScript.parse(content);
        } catch (Exception failure) {
            errorBanner.setText(failure.getMessage());
            errorBanner.setVisibility(View.VISIBLE);
            return;
        }
        Intent result = new Intent();
        result.putExtra(EXTRA_TOKEN, token);
        if (bridge != null) {
            try {
                ScriptEditorBridge.write(bridge, content);
            } catch (IOException failure) {
                if (content.length() <= 200_000) {
                    result.putExtra(RESULT_SAVED_INLINE, content);
                } else {
                    errorBanner.setText(strings.getString(R.string.write_failed, failure.getMessage()));
                    errorBanner.setVisibility(View.VISIBLE);
                    return;
                }
            }
        } else if (content.length() <= 200_000) {
            result.putExtra(RESULT_SAVED_INLINE, content);
        } else {
            errorBanner.setText(strings.getString(R.string.disconnected));
            errorBanner.setVisibility(View.VISIBLE);
            return;
        }
        deleteSessionCache();
        setResult(RESULT_OK, result);
        finish();
    }

    private void confirmClose() {
        if (editor == null || editor.getText().toString().equals(originalSource)) {
            deleteSessionCache();
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        Dialog dialog = new Dialog(NativeUi.settingsContext(this));
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(false);
        Context ctx = dialog.getContext();
        NativeUi material = new NativeUi();
        LinearLayout layout = NativeUi.dialogContainer(ctx);
        layout.addView(NativeUi.dialogHeroIcon(ctx, Icon.DELETE,
                NativeUi.errorContainer(ctx), NativeUi.onErrorContainer(ctx)));
        layout.addView(NativeUi.dialogTitle(ctx, strings.getString(R.string.discard_prompt), true),
                new LinearLayout.LayoutParams(-1, -2));
        TextView body = NativeUi.dialogBody(ctx, strings.getString(R.string.discard_message), true);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(-1, -2);
        bodyLp.topMargin = dp(10);
        layout.addView(body, bodyLp);

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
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
            deleteSessionCache();
            setResult(RESULT_CANCELED);
            finish();
        });
        LinearLayout.LayoutParams disLp = new LinearLayout.LayoutParams(-2, -2);
        disLp.setMarginStart(dp(8));
        actions.addView(discard, disLp);

        NativeUi.presentDialog(this, dialog, layout, NativeUi.DIALOG_COMPACT);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        confirmClose();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("orig", originalSource);
        File cache = sessionCacheFile();
        if (editor != null && cache != null) {
            try {
                File dir = cache.getParentFile();
                if (dir != null && (dir.isDirectory() || dir.mkdirs())) {
                    Files.write(cache.toPath(), editor.getText().toString().getBytes(StandardCharsets.UTF_8));
                }
            } catch (IOException ignored) {}
        }
    }

    @Override protected void onDestroy() {
        uiHandler.removeCallbacks(liveValidate);
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            backCallback = null;
        }
        if (isFinishing()) deleteSessionCache();
        if (binderLoader != null) { binderLoader.shutdownNow(); binderLoader = null; }
        if (editor != null) editor.release();
        super.onDestroy();
    }

    private File sessionCacheFile() {
        if (token.isEmpty()) return null;
        return new File(new File(getCacheDir(), "editor-session"), token.replaceAll("[^a-zA-Z0-9_-]", "_") + ".user.js");
    }

    private void deleteSessionCache() {
        File f = sessionCacheFile();
        if (f != null && f.isFile()) f.delete();
    }

    private enum EditorIcon { BACK, UNDO, REDO, SEARCH, WRAP, JUMP, PREV, NEXT }

    private Button toolbarButton(EditorIcon iconName, String desc, int color, Runnable action) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText("");
        b.setContentDescription(desc);
        b.setTooltipText(desc);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setPadding(0, 0, 0, 0);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((color & 0xffffff) | 0x20000000),
                null, roundRect(0xFFFFFFFF, 24)));
        b.setForeground(new EditorIconDrawable(iconName, color, dp(22)));
        b.setForegroundGravity(Gravity.CENTER);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private static final class EditorIconDrawable extends android.graphics.drawable.Drawable {
        private final EditorIcon name;
        private final int size;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        EditorIconDrawable(EditorIcon name, int color, int size) {
            this.name = name;
            this.size = size;
            paint.setColor(color);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { paint.setColorFilter(cf); }
        @SuppressWarnings("deprecation")
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }

        @Override public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float s = Math.min(b.width(), b.height()) / 24f;
            if (s <= 0f) return;
            paint.setStrokeWidth(2.1f * s);
            canvas.save();
            canvas.translate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f);
            android.graphics.Path p = new android.graphics.Path();
            switch (name) {
                case BACK -> {
                    p.moveTo(19 * s, 12 * s); p.lineTo(5 * s, 12 * s);
                    p.moveTo(11 * s, 6 * s); p.lineTo(5 * s, 12 * s); p.lineTo(11 * s, 18 * s);
                }
                case UNDO -> {
                    p.moveTo(9 * s, 7 * s); p.lineTo(4 * s, 11 * s); p.lineTo(9 * s, 15 * s);
                    p.moveTo(4 * s, 11 * s); p.lineTo(14.5f * s, 11 * s);
                    p.cubicTo(18 * s, 11 * s, 20 * s, 13 * s, 20 * s, 16 * s);
                    p.cubicTo(20 * s, 18.5f * s, 18 * s, 20 * s, 15 * s, 20 * s);
                    p.lineTo(12 * s, 20 * s);
                }
                case REDO -> {
                    p.moveTo(15 * s, 7 * s); p.lineTo(20 * s, 11 * s); p.lineTo(15 * s, 15 * s);
                    p.moveTo(20 * s, 11 * s); p.lineTo(9.5f * s, 11 * s);
                    p.cubicTo(6 * s, 11 * s, 4 * s, 13 * s, 4 * s, 16 * s);
                    p.cubicTo(4 * s, 18.5f * s, 6 * s, 20 * s, 9 * s, 20 * s);
                    p.lineTo(12 * s, 20 * s);
                }
                case SEARCH -> {
                    canvas.drawCircle(10.5f * s, 10.5f * s, 6.2f * s, paint);
                    p.moveTo(15.2f * s, 15.2f * s); p.lineTo(20 * s, 20 * s);
                }
                case WRAP -> {
                    p.moveTo(4 * s, 6 * s); p.lineTo(20 * s, 6 * s);
                    p.moveTo(4 * s, 12 * s); p.lineTo(16.5f * s, 12 * s);
                    p.cubicTo(19 * s, 12 * s, 20 * s, 13.5f * s, 20 * s, 15.5f * s);
                    p.cubicTo(20 * s, 17.5f * s, 19 * s, 19 * s, 16.5f * s, 19 * s);
                    p.lineTo(12 * s, 19 * s);
                    p.moveTo(14.5f * s, 16.5f * s); p.lineTo(12 * s, 19 * s); p.lineTo(14.5f * s, 21.5f * s);
                    p.moveTo(4 * s, 18 * s); p.lineTo(8.5f * s, 18 * s);
                }
                case JUMP -> {
                    p.moveTo(9 * s, 4 * s); p.lineTo(7 * s, 20 * s);
                    p.moveTo(17 * s, 4 * s); p.lineTo(15 * s, 20 * s);
                    p.moveTo(4 * s, 9 * s); p.lineTo(20 * s, 9 * s);
                    p.moveTo(3 * s, 15 * s); p.lineTo(19 * s, 15 * s);
                }
                case PREV -> {
                    p.moveTo(6 * s, 15 * s); p.lineTo(12 * s, 9 * s); p.lineTo(18 * s, 15 * s);
                }
                case NEXT -> {
                    p.moveTo(6 * s, 9 * s); p.lineTo(12 * s, 15 * s); p.lineTo(18 * s, 9 * s);
                }
            }
            canvas.drawPath(p, paint);
            canvas.restore();
        }
    }

    private Button chipButton(String label, String desc, int fg, int bg, int border) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setContentDescription(desc);
        b.setTooltipText(desc);
        b.setMinWidth(dp(48)); b.setMinimumWidth(dp(48));
        b.setMinHeight(dp(48)); b.setMinimumHeight(dp(48));
        b.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable d = roundRect(bg, 8);
        d.setStroke(Math.max(1, dp(1)), border);
        android.graphics.drawable.RippleDrawable ripple = new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((fg & 0xffffff) | 0x20000000),
                d, roundRect(0xFFFFFFFF, 8));
        b.setBackground(new android.graphics.drawable.InsetDrawable(ripple, 0, dp(7), 0, dp(7)));
        return b;
    }

    private LinearLayout.LayoutParams chipParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginStart(dp(4));
        return p;
    }

    private EditText compactInput(String hint, int fg, int fgSub, int bg, int border) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(14);
        e.setSingleLine(true);
        e.setMinHeight(dp(48));
        e.setTextColor(fg);
        e.setHintTextColor(fgSub);
        e.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable d = roundRect(bg, 8);
        d.setStroke(Math.max(1, dp(1)), border);
        e.setBackground(new android.graphics.drawable.InsetDrawable(d, 0, dp(5), 0, dp(5)));
        return e;
    }

    private GradientDrawable roundRect(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
