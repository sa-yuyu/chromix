// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.widget.TextView;
import io.github.chromix.script.UserScript;
import io.github.chromix.ui.NativeUi;
import io.github.rosemoe.sora.widget.CodeEditor;

final class EditorValidation {
    private final Activity activity;
    private final Context strings;
    private final CodeEditor editor;
    private final TextView errorBanner;
    private final android.os.Handler uiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable liveValidate = this::validateMetadataLive;

    EditorValidation(Activity activity, Context strings, CodeEditor editor, TextView errorBanner) {
        this.activity = activity;
        this.strings = strings;
        this.editor = editor;
        this.errorBanner = errorBanner;
    }

    void changed() {
        cancel();
        uiHandler.postDelayed(liveValidate, 500);
    }

    void cancel() {
        uiHandler.removeCallbacks(liveValidate);
    }

    void validateMetadataLive() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        String content = editor.getText().toString();
        if (content.trim().isEmpty()) {
            errorBanner.setVisibility(View.GONE);
            return;
        }
        try {
            UserScript parsed = UserScript.parse(content);
            if (!parsed.limitations.isEmpty()) {
                errorBanner.setTextColor(NativeUi.warning(activity));
                errorBanner.setBackgroundColor(NativeUi.warningContainer(activity));
                errorBanner.setText(strings.getString(R.string.unsupported, String.join(", ", parsed.limitations)));
                errorBanner.setVisibility(View.VISIBLE);
            } else {
                errorBanner.setVisibility(View.GONE);
            }
        } catch (Exception failure) {
            errorBanner.setTextColor(NativeUi.onErrorContainer(activity));
            errorBanner.setBackgroundColor(NativeUi.errorContainer(activity));
            errorBanner.setText(strings.getString(R.string.metadata_error, failure.getMessage()));
            errorBanner.setVisibility(View.VISIBLE);
        }
    }
}
