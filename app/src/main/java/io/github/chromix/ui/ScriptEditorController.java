package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;
import io.github.chromix.BuildConfig;
import io.github.chromix.ScriptEditorActivity;
import io.github.chromix.script.ScriptDraft;
import io.github.chromix.script.ScriptEditorBridge;
import io.github.chromix.script.ScriptEditorBuffer;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.UserScript;
import io.github.chromix.core.ModuleLog;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.Consumer;

/** Tracks editor results and saves through the same confirmation path for both editors. */
final class ScriptEditorController {
    private static final class EditRequest {
        final ScriptDraft draft;
        final ScriptStore.Entry original;
        final android.os.Binder bridge;
        String content;
        boolean inline;
        Review review;

        EditRequest(ScriptDraft draft, ScriptStore.Entry original, android.os.Binder bridge) {
            this.draft = draft;
            this.original = original;
            this.bridge = bridge;
        }
    }

    // Keep the exact version the user was asked to replace, never a dialog or its Activity.
    private record Review(UserScript parsed, ScriptStore.Entry expected, boolean duplicate, boolean conflict) {}
    private final NativeScriptUi ui;
    private final ScriptStore store;
    private final ModuleLog log;
    private static final String EDIT_SESSION = "io.github.chromix.pending_edit";
    private final HostSessions<Activity, EditRequest> sessions = new HostSessions<>();

    ScriptEditorController(NativeScriptUi ui, ScriptStore store, ModuleLog log) {
        this.ui = ui;
        this.store = store;
        this.log = log;
    }

    void saveState(Activity activity, Bundle state) {
        String token = sessions.token(activity);
        if (token != null) state.putString(EDIT_SESSION, token);
    }

    void restoreState(Activity activity, Bundle state) {
        if (state == null || sessions.get(activity) != null) return;
        sessions.attach(activity, state.getString(EDIT_SESSION));
        EditRequest pending = sessions.get(activity);
        if (pending != null && pending.review != null) {
            ui.post(() -> {
                if (sessions.get(activity) == pending && ui.alive(activity)) reviewResult(activity, pending);
            });
        }
    }

    void destroy(Activity activity) {
        EditRequest abandoned = sessions.detach(activity, activity.isFinishing());
        if (abandoned != null) abandoned.draft.delete();
    }

    void close() { sessions.close(request -> request.draft.delete()); }

    private void scriptFailure(ScriptStore.Entry entry, String stage, Exception failure) {
        log.failure(ModuleLog.Source.SCRIPT, entry == null ? "" : entry.id, stage,
                entry == null ? "" : ModuleLog.scriptName(entry.script.name), failure);
    }

    void openEditor(Activity activity, ScriptStore.Entry original, String source) {
        if (sessions.token(activity) != null) {
            ui.toast(activity, string(activity, R.string.script_edit_in_progress));
            return;
        }
        try {
            ScriptDraft draft = ScriptDraft.create(activity, source);
            launchEditor(activity, original, draft, false);
        } catch (Exception failure) {
            scriptFailure(original, string(activity, R.string.could_not_launch_script_editor), failure);
            ui.fileError(activity, string(activity, R.string.could_not_open_editor), failure.getMessage());
        }
    }

    private void launchEditor(Activity activity, ScriptStore.Entry original, ScriptDraft draft, boolean retry) {
        try {
            android.os.Binder bridge = ScriptEditorBridge.create(activity, draft.contentFile());
            Bundle bridgeBundle = new Bundle();
            bridgeBundle.putBinder(ScriptEditorActivity.EXTRA_BRIDGE_KEY, bridge);
            Intent intent = new Intent()
                    .setClassName(BuildConfig.APPLICATION_ID, ScriptEditorActivity.class.getName())
                    .putExtra(ScriptEditorActivity.EXTRA_BRIDGE_BUNDLE, bridgeBundle)
                    .putExtra(ScriptEditorActivity.EXTRA_TOKEN, draft.token)
                    .putExtra(ScriptEditorActivity.EXTRA_RETRY, retry)
                    .putExtra(ScriptEditorActivity.EXTRA_TITLE, original != null ? original.script.displayName(ModuleStrings.locale(activity)) : ModuleStrings.forHost(activity).getString(io.github.chromix.R.string.install_script))
                    .putExtra(ScriptEditorActivity.EXTRA_LOCALES, activity.getResources().getConfiguration().getLocales().toLanguageTags())
                    .putExtra(ScriptEditorActivity.EXTRA_DARK, NativeUi.dark(activity));
            sessions.start(activity, draft.token, new EditRequest(draft, original, bridge));
            try {
                activity.startActivityForResult(intent, ScriptManagerPage.EDIT_SCRIPT);
                return;
            } catch (RuntimeException unavailable) {
                sessions.take(activity, draft.token);
                // Fall back seamlessly to the in-process editor if the standalone Activity cannot start.
            }
            Bundle args = ChromeSettingsPages.args("editor");
            args.putString("draft", draft.token);
            if (original != null) {
                args.putString("scriptId", original.id);
                args.putLong("updatedAt", original.updatedAt);
                args.putString("sourceUrl", original.sourceUrl);
            }
            ui.pages.open(activity, args);
        } catch (Exception failure) {
            if (!retry) draft.delete();
            scriptFailure(original, string(activity, R.string.could_not_launch_script_editor), failure);
            ui.fileError(activity, string(activity, R.string.could_not_open_editor), failure.getMessage());
        }
    }

    boolean handleEditResult(Activity activity, int request, int result, Intent data) {
        if (request != ScriptManagerPage.EDIT_SCRIPT) return false;
        EditRequest pending = sessions.get(activity);
        if (pending == null || pending.review != null) return false;
        String returned = data == null ? null : data.getStringExtra(ScriptEditorActivity.EXTRA_TOKEN);
        if (!pending.draft.token.equals(returned) && !(result == Activity.RESULT_CANCELED && returned == null)) {
            ui.fileError(activity, string(activity, R.string.could_not_save), string(activity, R.string.could_not_verify_editor_response));
            return true;
        }
        if (result != Activity.RESULT_OK) {
            sessions.detach(activity, true);
            pending.draft.delete();
            return true;
        }
        try {
            String inline = data.getStringExtra(ScriptEditorActivity.RESULT_SAVED_INLINE);
            pending.inline = inline != null;
            pending.content = inline != null ? inline : pending.draft.read();
        } catch (Exception failure) {
            sessions.detach(activity, true);
            scriptFailure(pending.original, string(activity, R.string.could_not_read_saved_script), failure);
            ui.confirm(activity, string(activity, R.string.could_not_save), failure.getMessage(),
                    string(activity, R.string.keep_editing), string(activity, R.string.cancel),
                    () -> launchEditor(activity, pending.original, pending.draft, true),
                    pending.draft::delete);
            return true;
        }
        reviewResult(activity, pending);
        return true;
    }

    private void reviewResult(Activity activity, EditRequest pending) {
        Runnable resume = () -> {
            if (!ui.alive(activity) || sessions.get(activity) != pending) return;
            sessions.detach(activity, true);
            try {
                if (pending.inline) pending.draft.write(pending.content);
                launchEditor(activity, pending.original, pending.draft, true);
            } catch (java.io.IOException failure) {
                pending.draft.delete();
                openEditor(activity, pending.original, pending.content);
            }
        };
        commitEditedScript(activity, pending.original, pending.content, pending, () -> {
            sessions.detach(activity, true);
            pending.draft.delete();
            ui.toast(activity, string(activity, R.string.saved_reload_the_page_to_apply));
            ui.notifyUpdates();
        }, message -> {
            ui.toast(activity, string(activity, R.string.could_not_save) + "\n" + message);
            resume.run();
        }, resume);
    }

    private Review prepareReview(Activity activity, ScriptStore.Entry original, String content) {
        UserScript parsed = UserScript.parse(content);
        if (original != null && !original.sameContent(store.find(original.id)))
            return new Review(parsed, original, false, true);
        ScriptStore.Entry duplicate = store.duplicate(parsed, original == null ? null : original.id);
        if (original != null && duplicate != null)
            throw new IllegalArgumentException(string(activity, R.string.choose_a_different_name_or_namespace_a_script));
        return new Review(parsed, original == null ? duplicate : original, duplicate != null, false);
    }

    private void commitEditedScript(Activity activity, ScriptStore.Entry original, String content, EditRequest pending,
            Runnable onSaved, Consumer<String> onError, Runnable onCancel) {
        try {
            Review review = pending != null && pending.review != null ? pending.review
                    : prepareReview(activity, original, content);
            if (pending != null) pending.review = review;
            java.util.function.BooleanSupplier current = () -> ui.alive(activity)
                    && (pending == null || sessions.get(activity) == pending && pending.review == review);
            // A changed base becomes a new import. Matching identities require the usual explicit confirmation.
            if (review.conflict) {
                ui.confirm(activity, string(activity, R.string.could_not_save),
                        string(activity, R.string.script_edit_conflict), string(activity, R.string.review_as_import),
                        string(activity, R.string.keep_editing), () -> {
                            if (!current.getAsBoolean()) return;
                            if (pending != null) pending.review = null;
                            commitEditedScript(activity, null, content, pending, onSaved, onError, onCancel);
                        }, onCancel);
                return;
            }
            Runnable save = () -> {
                if (!current.getAsBoolean()) return;
                try {
                    store.saveEdited(review.expected, content);
                } catch (ScriptStore.EditConflict conflict) {
                    onError.accept(string(activity, R.string.script_edit_conflict));
                    return;
                } catch (Exception failure) {
                    scriptFailure(review.expected, string(activity, R.string.could_not_save_script), failure);
                    onError.accept(failure.getMessage());
                    return;
                }
                onSaved.run();
            };
            UserScript parsed = review.parsed;
            ScriptStore.Entry duplicate = review.duplicate ? review.expected : null;
            String warning = duplicate == null ? "" : ModuleStrings.forHost(activity).getString(
                    R.string.this_will_update_script, duplicate.script.displayName(ModuleStrings.locale(activity)))
                    + string(activity, R.string.version_label_text) + ui.version(activity, duplicate.script) + " → " + ui.version(activity, parsed) + "\n"
                    + string(activity, R.string.keeps_the_current_enabled_state_and_site_settings);
            if (!parsed.limitations.isEmpty()) warning += string(activity, R.string.the_script_will_not_run_with_these_unsupported)
                    + String.join(string(activity, R.string.script_list_separator), parsed.limitations);
            if (!warning.isEmpty()) {
                ui.confirm(activity, string(activity, R.string.save_script), warning,
                        string(activity, R.string.save), string(activity, R.string.cancel), save, onCancel);
            } else save.run();
        } catch (Exception failure) {
            scriptFailure(original, string(activity, R.string.script_validation_failed), failure);
            onError.accept(failure.getMessage());
        }
    }

    View buildFallbackEditor(ChromeSettingsPages.Page page) throws Exception {
        Activity activity = page.activity;
        ScriptDraft draft = new ScriptDraft(activity, page.args.getString("draft"));
        String source = draft.original();
        ScriptStore.Entry original = page.args.containsKey("scriptId")
                ? ScriptStore.Entry.editBase(page.args.getString("scriptId"), source,
                        page.args.getString("sourceUrl", ""), page.args.getLong("updatedAt")) : null;
        LinearLayout layout = ui.pageLayout(activity); Context context = layout.getContext();
        ui.text(layout, string(activity, R.string.supports_match_include_exclude_and_run_at_including), 13);
        ScriptEditorBuffer buffer = new ScriptEditorBuffer(draft.read());
        int[] part = {Math.max(0, Math.min(page.args.getInt("part", 0), buffer.count() - 1))};
        EditText code = ui.material.input(context); code.setText(buffer.page(part[0])); code.setHint(string(activity, R.string.paste_the_complete_user_js_source_including_metadata));
        // Source is already retained in ScriptDraft; never also parcel the full Editable.
        code.setSaveEnabled(false); code.setFreezesText(false);
        code.setGravity(Gravity.TOP | Gravity.START); code.setTypeface(Typeface.MONOSPACE); code.setTextSize(UiMetrics.SUPPORTING);
        code.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (buffer.count() > 1) {
            TextView position = ui.secondary(layout, "");
            LinearLayout navigation = ui.actions(layout);
            Runnable retain = () -> buffer.replace(part[0], code.getText().toString());
            Runnable show = () -> {
                code.setText(buffer.page(part[0])); code.setSelection(0);
                position.setText(string(activity, R.string.source_section) + (part[0] + 1) + " / " + buffer.count() + string(activity, R.string.saves_the_entire_script));
            };
            ui.button(navigation, string(activity, R.string.previous_section), () -> { if (part[0] > 0) { retain.run(); part[0]--; show.run(); } });
            ui.button(navigation, string(activity, R.string.next_section), () -> { if (part[0] + 1 < buffer.count()) { retain.run(); part[0]++; show.run(); } });
            show.run();
        }
        layout.addView(code, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView error = ui.text(layout, "", 13);
        int cursor = Math.min(page.args.getInt("cursor", 0), code.length());
        code.setSelection(cursor);
        page.saveState = () -> {
            if (page.leaving) return;
            try {
                buffer.replace(part[0], code.getText().toString()); draft.write(buffer.source());
                page.args.putInt("part", part[0]); page.args.putInt("cursor", code.getSelectionStart());
            } catch (Exception failure) {
                scriptFailure(original, string(activity, R.string.could_not_save_script_draft), failure);
                error.setText(string(activity, R.string.could_not_save_draft) + failure.getMessage());
            }
        };
        LinearLayout editorActions = ui.actions(layout);
        ui.button(editorActions, string(activity, R.string.save), true, () -> {
            buffer.replace(part[0], code.getText().toString());
            commitEditedScript(activity, original, buffer.source(), null, () -> {
                draft.delete(); page.finish(); ui.notifyUpdates(); ui.toast(context, string(activity, R.string.saved_reload_the_page_to_apply));
            }, error::setText, null);
        });
        page.close = () -> {
            buffer.replace(part[0], code.getText().toString());
            if (buffer.source().equals(source)) { draft.delete(); page.finish(); return; }
            ui.confirmDanger(activity, string(activity, R.string.discard_prompt), "", string(activity, R.string.discard), string(activity, R.string.keep_editing), () -> { draft.delete(); page.finish(); });
        };
        ui.button(editorActions, string(activity, R.string.cancel), () -> page.close.run());
        return layout;
    }
}
