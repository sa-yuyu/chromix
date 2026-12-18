// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix;

import android.app.Activity;
import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.chromix.EditorControls.EditorIcon;
import io.github.rosemoe.sora.event.PublishSearchResultEvent;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.EditorSearcher;

final class EditorSearch {
    private final Activity activity;
    private final Context strings;
    private final CodeEditor editor;
    private final EditorControls controls;
    private boolean searchCaseInsensitive = true;
    private boolean searchRegex;
    private LinearLayout searchBar;
    private EditText findInput, replaceInput;
    private TextView searchCount;
    private Button previous, next, replaceOne, replaceAll;

    EditorSearch(Activity activity, Context strings, CodeEditor editor, EditorControls controls) {
        this.activity = activity;
        this.strings = strings;
        this.editor = editor;
        this.controls = controls;
    }

    void addTo(LinearLayout root, int barBg, int fg, int fgSub, int accent, int inputBg, int dividerColor) {
        searchBar = new LinearLayout(activity);
        searchBar.setOrientation(LinearLayout.VERTICAL);
        searchBar.setBackgroundColor(barBg);
        searchBar.setPadding(controls.dp(10), controls.dp(4), controls.dp(10), controls.dp(8));
        searchBar.setVisibility(View.GONE);
        root.addView(searchBar, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout findRow = new LinearLayout(activity);
        findRow.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.addView(findRow, new LinearLayout.LayoutParams(-1, -2));

        findInput = controls.compactInput(strings.getString(R.string.find_text), fg, fgSub, inputBg, dividerColor);
        findRow.addView(findInput, new LinearLayout.LayoutParams(0, -2, 1));

        searchCount = new TextView(activity);
        searchCount.setTextSize(12);
        searchCount.setTextColor(fgSub);
        searchCount.setPadding(controls.dp(6), 0, controls.dp(6), 0);
        findRow.addView(searchCount);

        Button caseBtn = controls.chipButton("Aa", strings.getString(R.string.match_case), fg, barBg, dividerColor);
        caseBtn.setOnClickListener(v -> {
            searchCaseInsensitive = !searchCaseInsensitive;
            caseBtn.setTextColor(searchCaseInsensitive ? fgSub : accent);
            triggerSearch();
        });
        caseBtn.setTextColor(fgSub);
        findRow.addView(caseBtn, controls.chipParams());

        Button regexBtn = controls.chipButton(".*", strings.getString(R.string.regex), fg, barBg, dividerColor);
        regexBtn.setOnClickListener(v -> {
            searchRegex = !searchRegex;
            regexBtn.setTextColor(searchRegex ? accent : fgSub);
            triggerSearch();
        });
        regexBtn.setTextColor(fgSub);
        findRow.addView(regexBtn, controls.chipParams());

        previous = controls.toolbarButton(EditorIcon.PREV, strings.getString(R.string.previous_match), fg,
                () -> { if (editor.getSearcher().hasQuery()) editor.getSearcher().gotoPrevious(); });
        next = controls.toolbarButton(EditorIcon.NEXT, strings.getString(R.string.next_match), fg,
                () -> { if (editor.getSearcher().hasQuery()) editor.getSearcher().gotoNext(); });
        findRow.addView(previous, new LinearLayout.LayoutParams(controls.dp(48), controls.dp(48)));
        findRow.addView(next, new LinearLayout.LayoutParams(controls.dp(48), controls.dp(48)));

        LinearLayout replaceRow = new LinearLayout(activity);
        replaceRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rrParams = new LinearLayout.LayoutParams(-1, -2);
        rrParams.topMargin = controls.dp(6);
        searchBar.addView(replaceRow, rrParams);

        replaceInput = controls.compactInput(strings.getString(R.string.replace_with), fg, fgSub, inputBg, dividerColor);
        replaceRow.addView(replaceInput, new LinearLayout.LayoutParams(0, -2, 1));

        replaceOne = controls.chipButton(strings.getString(R.string.replace), strings.getString(R.string.replace_match), fg, barBg, dividerColor);
        replaceOne.setOnClickListener(v -> {
            if (editor.getSearcher().hasQuery()) editor.getSearcher().replaceCurrentMatch(replaceInput.getText().toString());
        });
        replaceRow.addView(replaceOne, controls.chipParams());

        replaceAll = controls.chipButton(strings.getString(R.string.all), strings.getString(R.string.replace_all), fg, barBg, dividerColor);
        replaceAll.setOnClickListener(v -> {
            if (editor.getSearcher().hasQuery()) editor.getSearcher().replaceAll(replaceInput.getText().toString());
        });
        replaceRow.addView(replaceAll, controls.chipParams());

        findInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { triggerSearch(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        editor.subscribeEvent(PublishSearchResultEvent.class, (event, unsubscribe) -> updateSearchCount());
    }

    void toggleSearch() {
        boolean show = searchBar.getVisibility() != View.VISIBLE;
        searchBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            findInput.requestFocus();
            triggerSearch();
        } else {
            clearQuery("");
        }
    }

    private void enableActions(boolean enabled) {
        for (Button button : new Button[]{previous, next, replaceOne, replaceAll}) {
            button.setEnabled(enabled);
            button.setAlpha(enabled ? 1f : .38f);
        }
    }

    private void clearQuery(String message) {
        editor.getSearcher().stopSearch();
        enableActions(false);
        searchCount.setText(message);
    }

    private void triggerSearch() {
        String query = findInput.getText().toString();
        if (query.isEmpty()) {
            clearQuery("");
            return;
        }
        try {
            int type = searchRegex ? EditorSearcher.SearchOptions.TYPE_REGULAR_EXPRESSION
                    : EditorSearcher.SearchOptions.TYPE_NORMAL;
            editor.getSearcher().search(query, new EditorSearcher.SearchOptions(type, searchCaseInsensitive));
            enableActions(true);
        } catch (java.util.regex.PatternSyntaxException invalidRegex) {
            // Sora validates the new expression before replacing the previous query.
            clearQuery(strings.getString(R.string.invalid_regex));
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
}
