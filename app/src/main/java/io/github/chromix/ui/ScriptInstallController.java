package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;
import io.github.chromix.script.ScriptRemote;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.ScriptUpdateController;
import io.github.chromix.script.UserScript;
import io.github.chromix.core.ModuleLog;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Owns pending online previews and cancellation for each host activity. */
final class ScriptInstallController {
    private final NativeScriptUi ui;
    private final ScriptStore store;
    private final ScriptUpdateController updater;
    private final ScriptRemote remote;
    private final ExecutorService network;
    private final ModuleLog log;
    private final Map<Activity, Dialog> onlineInstalls = new WeakHashMap<>();

    ScriptInstallController(NativeScriptUi ui, ScriptStore store, ScriptUpdateController updater,
                            ScriptRemote remote, ExecutorService network, ModuleLog log) {
        this.ui = ui;
        this.store = store;
        this.updater = updater;
        this.remote = remote;
        this.network = network;
        this.log = log;
    }

    void destroy(Activity activity) {
        Dialog dialog = onlineInstalls.remove(activity);
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
    }

    void downloadOnline(Activity activity, String address) {
        Dialog existing = onlineInstalls.get(activity);
        if (existing != null && existing.isShowing()) return;
        boolean incognito = ui.activeTabIncognito(activity);
        Dialog progress = ui.dialog(activity, string(activity, R.string.download_script), false, incognito);
        progress.setCanceledOnTouchOutside(false);
        Context pCtx = progress.getContext();
        LinearLayout pLayout = NativeUi.dialogContainer(pCtx);

        LinearLayout header = new LinearLayout(pCtx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ProgressBar spinner = new android.widget.ProgressBar(pCtx);
        spinner.setIndeterminate(true);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(NativeUi.accent(pCtx)));
        spinner.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams spinLp = new LinearLayout.LayoutParams(
                NativeScriptUi.dp(pCtx, 28), NativeScriptUi.dp(pCtx, 28));
        spinLp.setMarginEnd(NativeScriptUi.dp(pCtx, 16));
        header.addView(spinner, spinLp);

        LinearLayout headerCopy = new LinearLayout(pCtx);
        headerCopy.setOrientation(LinearLayout.VERTICAL);
        headerCopy.addView(NativeUi.dialogTitle(pCtx, string(activity, R.string.downloading_script), false),
                new LinearLayout.LayoutParams(-1, -2));
        String host = java.net.URI.create(address).getHost();
        TextView hostView = NativeUi.dialogBody(pCtx, host == null ? address : host, false);
        hostView.setMaxLines(1);
        hostView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hostLp = new LinearLayout.LayoutParams(-1, -2);
        hostLp.topMargin = NativeScriptUi.dp(pCtx, 2);
        headerCopy.addView(hostView, hostLp);
        header.addView(headerCopy, new LinearLayout.LayoutParams(0, -2, 1));
        pLayout.addView(header, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout pActions = NativeUi.dialogActions(pCtx, false);
        LinearLayout.LayoutParams pActLp = new LinearLayout.LayoutParams(-1, -2);
        pActLp.topMargin = NativeScriptUi.dp(pCtx, 20);
        pLayout.addView(pActions, pActLp);
        Button cancelDownload = ui.material.tonalButton(pCtx);
        cancelDownload.setText(string(activity, R.string.cancel));
        cancelDownload.setOnClickListener(v -> progress.dismiss());
        pActions.addView(cancelDownload, new LinearLayout.LayoutParams(-2, -2));
        if (!NativeUi.presentDialog(activity, progress, pLayout, NativeUi.DIALOG_COMPACT)) return;

        Future<?> task = network.submit(() -> {
            try {
                UserScript parsed = remote.download(address);
                ui.main.post(() -> {
                    if (!progress.isShowing() || !ui.alive(activity)) return;
                    progress.dismiss();
                    ScriptStore.Entry previous = store.duplicate(parsed, null);
                    Dialog preview = showInstallPreview(activity, parsed, previous, address, incognito);
                    if (preview != null) {
                        onlineInstalls.put(activity, preview);
                        preview.setOnDismissListener(ignored -> onlineInstalls.remove(activity, preview));
                    }
                });
            } catch (Exception failure) {
                ui.main.post(() -> {
                    if (!progress.isShowing() || !ui.alive(activity)) return;
                    boolean validation = failure instanceof IllegalArgumentException;
                    int logRes = validation ? R.string.could_not_install_online_script : R.string.could_not_download_online_script;
                    log.remoteFailure(ModuleLog.Source.SCRIPT, string(activity, logRes), address, failure);
                    progress.dismiss();
                    ui.fileError(activity, string(activity, errorTitleRes(failure)), ScriptUpdateController.networkError(failure));
                });
            }
        });
        onlineInstalls.put(activity, progress);
        progress.setOnDismissListener(dialog -> {
            task.cancel(true); onlineInstalls.remove(activity, progress);
        });
    }

    static int errorTitleRes(Exception failure) {
        return failure instanceof IllegalArgumentException ? R.string.script_validation_failed : R.string.download_failed;
    }

    private Dialog showInstallPreview(Activity activity, UserScript parsed, ScriptStore.Entry previous, String address,
            boolean incognito) {
        return new ScriptInstallPreview(ui).show(activity, parsed, previous, address, incognito, () -> {
            String id;
            try {
                id = store.installOnline(previous, parsed.source, address);
            } catch (Exception failure) {
                log.remoteFailure(ModuleLog.Source.SCRIPT, string(activity, R.string.could_not_install_online_script), address, failure);
                ui.fileError(activity, string(activity, R.string.installation_failed), failure.getMessage());
                return;
            }
            updater.forget(id);
            ui.notifyUpdates();
            ui.toast(activity, string(activity, R.string.saved_reload_the_page_to_apply));
        });
    }
}
