// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix;

import io.github.chromix.script.ScriptDraft;
import java.io.IOException;

/** Retains the initial baseline across draft saves. A failed save reopened for retry is always dirty. */
final class EditorState {
    private final String original;
    boolean wordWrap = true;

    EditorState(String original, boolean retry) {
        this.original = retry ? null : original;
    }

    boolean dirty(String content) {
        return !content.equals(original);
    }

    void saveDraft(ScriptDraft draft, String content) throws IOException {
        if (original != null && !draft.hasOriginal()) draft.writeOriginal(original);
        draft.write(content);
    }
}
