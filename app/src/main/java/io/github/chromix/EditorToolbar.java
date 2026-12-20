// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.chromix.EditorControls.EditorIcon;
import io.github.chromix.ui.NativeUi;
import io.github.rosemoe.sora.widget.CodeEditor;

final class EditorToolbar {
    private final Activity activity;
    private final Context strings;
    private final CodeEditor editor;
    private Button saveButton;
    private final EditorControls controls;
    private Button undoBtn, redoBtn, wrapBtn;
    private TextView subtitleView;
    private EditorState state;
    private int cleanLength = -1;
    private boolean dirty;
    private int lastLines = 1, lastChars;
    private Dialog jumpDialog;
    private final android.os.Handler uiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable refreshDirty = this::recomputeDirty;

    EditorToolbar(Activity activity, Context strings, CodeEditor editor, EditorControls controls) {
        this.activity = activity;
        this.strings = strings;
        this.editor = editor;
        this.controls = controls;
    }

    void addTo(LinearLayout root, String title, EditorState state, int cleanLength, Runnable back, Runnable save,
            Runnable search, int barBg, int fg, int fgSub, int accent) {
        this.state = state;
        this.cleanLength = cleanLength;
        int onAccent = NativeUi.onAccent(activity);
        // Top App Bar: Back + Title/Subtitle + primary Save CTA (full width for title, 48dp+ targets)
        LinearLayout toolbar = new LinearLayout(activity);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(barBg);
        toolbar.setMinimumHeight(controls.dp(56));
        toolbar.setPadding(controls.dp(4), controls.dp(4), controls.dp(12), controls.dp(4));
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));

        Button backBtn = controls.toolbarButton(EditorIcon.BACK, strings.getString(R.string.back), fg, back);
        toolbar.addView(backBtn, new LinearLayout.LayoutParams(controls.dp(48), controls.dp(48)));

        LinearLayout titleBox = new LinearLayout(activity);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setPadding(controls.dp(6), 0, controls.dp(8), 0);
        toolbar.addView(titleBox, new LinearLayout.LayoutParams(0, -2, 1));

        TextView titleView = new TextView(activity);
        titleView.setText(TextUtils.isEmpty(title) ? strings.getString(R.string.edit_script) : title);
        titleView.setTextSize(17);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setTextColor(fg);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(titleView);

        subtitleView = new TextView(activity);
        subtitleView.setTextSize(12);
        subtitleView.setTextColor(fgSub);
        subtitleView.setSingleLine(true);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(subtitleView);

        Button saveBtn = saveButton = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        saveBtn.setText(strings.getString(R.string.save));
        saveBtn.setAllCaps(false);
        saveBtn.setTextSize(14);
        saveBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        saveBtn.setTextColor(onAccent);
        android.graphics.drawable.RippleDrawable saveRipple = new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((onAccent & 0xffffff) | 0x24000000),
                controls.roundRect(accent, 18), null);
        saveBtn.setBackground(new android.graphics.drawable.InsetDrawable(saveRipple, 0, controls.dp(6), 0, controls.dp(6)));
        saveBtn.setMinWidth(controls.dp(68)); saveBtn.setMinimumWidth(controls.dp(68));
        saveBtn.setMinHeight(controls.dp(48)); saveBtn.setMinimumHeight(controls.dp(48));
        saveBtn.setPadding(controls.dp(18), 0, controls.dp(18), 0);
        saveBtn.setOnClickListener(v -> save.run());
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(-2, -2);
        saveParams.setMarginStart(controls.dp(4));
        toolbar.addView(saveBtn, saveParams);

        // Editor tools strip: spacious 48dp x 48dp targets without crowding the title
        LinearLayout actionStrip = new LinearLayout(activity);
        actionStrip.setOrientation(LinearLayout.HORIZONTAL);
        actionStrip.setGravity(Gravity.CENTER_VERTICAL);
        actionStrip.setBackgroundColor(barBg);
        actionStrip.setPadding(controls.dp(8), 0, controls.dp(8), controls.dp(2));
        root.addView(actionStrip, new LinearLayout.LayoutParams(-1, -2));

        undoBtn = controls.toolbarButton(EditorIcon.UNDO, strings.getString(R.string.undo), fg, () -> { if (editor.canUndo()) editor.undo(); });
        redoBtn = controls.toolbarButton(EditorIcon.REDO, strings.getString(R.string.redo), fg, () -> { if (editor.canRedo()) editor.redo(); });
        Button searchBtn = controls.toolbarButton(EditorIcon.SEARCH, strings.getString(R.string.find_replace), fg, search);
        wrapBtn = controls.toolbarButton(EditorIcon.WRAP, strings.getString(R.string.wrap), fg, this::toggleWrap);
        Button jumpBtn = controls.toolbarButton(EditorIcon.JUMP, strings.getString(R.string.jump_line), fg, this::promptJumpToLine);

        actionStrip.addView(undoBtn, new LinearLayout.LayoutParams(controls.dp(48), controls.dp(48)));
        actionStrip.addView(redoBtn, new LinearLayout.LayoutParams(controls.dp(48), controls.dp(48)));
        actionStrip.addView(searchBtn, new LinearLayout.LayoutParams(controls.dp(48), controls.dp(48)));
        actionStrip.addView(wrapBtn, new LinearLayout.LayoutParams(controls.dp(48), controls.dp(48)));
        actionStrip.addView(jumpBtn, new LinearLayout.LayoutParams(controls.dp(48), controls.dp(48)));

    }

    void saving(boolean value) { saveButton.setEnabled(!value); }

    void initializeToolbarState() {
        updateControls();
        recomputeDirty();
    }

    void updateToolbarState() {
        updateControls();
        lastLines = editor.getLineCount();
        lastChars = editor.getText().length();
        if (cleanLength < 0 || lastChars != cleanLength) {
            uiHandler.removeCallbacks(refreshDirty);
            dirty = true;
            updateSubtitle();
        } else {
            updateSubtitle();
            uiHandler.removeCallbacks(refreshDirty);
            uiHandler.postDelayed(refreshDirty, 250);
        }
    }

    private void updateControls() {
        undoBtn.setEnabled(editor.canUndo());
        undoBtn.setAlpha(editor.canUndo() ? 1f : 0.35f);
        redoBtn.setEnabled(editor.canRedo());
        redoBtn.setAlpha(editor.canRedo() ? 1f : 0.35f);
        wrapBtn.setAlpha(state.wordWrap ? 1f : 0.45f);
    }

    private void recomputeDirty() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        lastLines = editor.getLineCount();
        lastChars = editor.getText().length();
        dirty = cleanLength < 0 || lastChars != cleanLength || state.dirty(editor.getText().toString());
        updateSubtitle();
    }

    private void updateSubtitle() {
        subtitleView.setText(strings.getString(dirty ? R.string.editor_modified : R.string.editor_status,
                lastLines, formatSize(lastChars)));
    }

    void dismissDialogs() {
        uiHandler.removeCallbacks(refreshDirty);
        if (jumpDialog != null) {
            jumpDialog.dismiss();
            jumpDialog = null;
        }
    }

    private String formatSize(int chars) {
        return chars >= 1024 ? String.format(java.util.Locale.ROOT, "%.1f KB", chars / 1024.0) : strings.getString(R.string.character_count, chars);
    }

    private void toggleWrap() {
        state.wordWrap = !state.wordWrap;
        editor.setWordwrap(state.wordWrap);
        updateControls();
        NativeUi.snackbar(editor, state.wordWrap ? strings.getString(R.string.wrap_on) : strings.getString(R.string.wrap_off), null, null);
    }

    private void promptJumpToLine() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (jumpDialog != null) {
            jumpDialog.dismiss();
            jumpDialog = null;
        }
        int lineCount = Math.max(1, editor.getLineCount());
        Dialog dialog = new Dialog(NativeUi.settingsContext(activity));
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
        fieldLp.topMargin = controls.dp(14);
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
        actLp.topMargin = controls.dp(20);
        layout.addView(actions, actLp);

        Button cancel = material.tonalButton(ctx);
        cancel.setText(strings.getString(R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, -2));

        Button go = material.button(ctx, true);
        go.setText(strings.getString(R.string.jump));
        go.setOnClickListener(v -> submit.run());
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(-2, -2);
        goLp.setMarginStart(controls.dp(8));
        actions.addView(go, goLp);

        dialog.setOnDismissListener(ignored -> { if (jumpDialog == dialog) jumpDialog = null; });
        if (NativeUi.presentDialog(activity, dialog, layout, NativeUi.DIALOG_COMPACT)) jumpDialog = dialog;
    }
}
