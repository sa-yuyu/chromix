package io.github.chromix.ui;

import io.github.chromix.core.DiagnosticMessages;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;







import io.github.chromix.BuildConfig;
import io.github.chromix.script.DocumentResult;
import io.github.chromix.script.ScriptFile;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.UserScript;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.NtpShortcutsPolicy;
import io.github.chromix.host.PlusHomepage;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.core.BackupArchive;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Manages SAF document import/export, backup creation/restore, and log export. */
final class BackupTransferController {
    static final int IMPORT_SCRIPT = 28741;
    static final int EXPORT = 28742;
    static final int IMPORT_BACKUP = 28743;

    private static final class ExportPayload {
        final byte[] bytes;
        volatile File tempFile;
        boolean launched;

        ExportPayload(byte[] bytes) { this.bytes = bytes; }

        void cleanup() { if (tempFile != null) tempFile.delete(); }
    }

    private record ImportRequest(int code, EnumSet<BackupArchive.Part> selected) {}

    private final NativeScriptUi ui;
    private final ScriptStore store;
    private final AdBlockService adblock;
    private final ModuleLog log;
    private final ExecutorService files = Executors.newSingleThreadExecutor(ReloadWorkers.named("Script-files"));
    private final Map<Activity, ExportPayload> exports = new WeakHashMap<>();
    private final Map<Activity, ImportRequest> imports = new WeakHashMap<>();

    BackupTransferController(NativeScriptUi ui, ScriptStore store, AdBlockService adblock, ModuleLog log) {
        this.ui = ui;
        this.store = store;
        this.adblock = adblock;
        this.log = log;
    }

    void runFile(Runnable action) {
        files.execute(action);
    }

    void close() {
        files.shutdownNow();
        for (ExportPayload pending : exports.values()) pending.cleanup();
        exports.clear();
        imports.clear();
    }

    void destroy(Activity activity) {
        ExportPayload pendingExport = exports.remove(activity);
        if (pendingExport != null) pendingExport.cleanup();
        imports.remove(activity);
    }

    // Reserve on the UI thread before queueing any work. All export types share one result code.
    private boolean reserve(Activity activity, ExportPayload pending) {
        if (exports.containsKey(activity)) {
            ui.toast(activity, string(activity, R.string.export_in_progress));
            return false;
        }
        exports.put(activity, pending);
        return true;
    }

    void startBackupExport(Activity activity, EnumSet<BackupArchive.Part> selected) {
        ExportPayload pending = new ExportPayload(null);
        if (!reserve(activity, pending)) return;
        try {
            ui.toast(activity, string(activity, R.string.preparing_backup));
            runFile(() -> {
                try {
                    pending.tempFile = File.createTempFile("chromix-backup-", ".zip", activity.getCacheDir());
                    store.backupToFile(selected, pending.tempFile);
                    ui.main.post(() -> {
                        if (exports.get(activity) != pending || !ui.alive(activity)) {
                            exports.remove(activity, pending);
                            pending.cleanup();
                            return;
                        }
                        ui.attempt(activity, () -> launch(activity, pending, BackupPage.exportFileName(), "application/zip"));
                    });
                } catch (Exception failure) {
                    pending.cleanup();
                    ui.main.post(() -> {
                        if (exports.remove(activity, pending) && ui.alive(activity))
                            ui.fileError(activity, string(activity, R.string.export_failed), failure.getMessage());
                    });
                }
            });
        } catch (RuntimeException failure) {
            exports.remove(activity, pending);
            throw failure;
        }
    }

    void exportModuleLog(Activity activity) {
        try {
            String chromeVersion = string(activity, R.string.unknown);
            try { chromeVersion = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName; }
            catch (Exception ignored) { }
            String header = "Module: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"
                    + " | Chrome: " + chromeVersion
                    + " | Android: " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")\n"
                    + "Runtime: " + DiagnosticMessages.display(ModuleStrings.forHost(activity), HookStatus.runtime()) + "\n"
                    + "Native DevTools: " + DiagnosticMessages.display(ModuleStrings.forHost(activity), NativeDevToolsBridge.status());
            String content = log.exportLog(header, ModuleStrings.forHost(activity));
            String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new java.util.Date());
            export(activity, content, "chrome-userscripts-" + stamp + ".log", "text/plain");
        } catch (Exception failure) {
            ui.fileError(activity, string(activity, R.string.could_not_export_log), failure.getMessage());
        }
    }

    void export(Activity activity, String text, String name, String mime) {
        ExportPayload pending = new ExportPayload(text.getBytes(StandardCharsets.UTF_8));
        if (reserve(activity, pending)) launch(activity, pending, name, mime);
    }

    private void launch(Activity activity, ExportPayload pending, String name, String mime) {
        pending.launched = true;
        try {
            activity.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name), EXPORT);
        } catch (RuntimeException failure) {
            exports.remove(activity, pending);
            pending.cleanup();
            throw failure;
        }
    }

    void selectFile(Activity activity, int request) {
        imports.put(activity, new ImportRequest(request, EnumSet.noneOf(BackupArchive.Part.class)));
        try {
            activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false), request);
        } catch (RuntimeException failure) {
            imports.remove(activity);
            if (request == IMPORT_SCRIPT) {
                log.failure(ModuleLog.Source.SCRIPT, "", string(activity, R.string.could_not_open_file_picker), "", failure);
            }
            throw failure;
        }
    }

    boolean handleActivityResult(Activity activity, int request, int result, Intent data) {
        if (request != IMPORT_SCRIPT && request != IMPORT_BACKUP && request != EXPORT) return false;
        ImportRequest pending = imports.get(activity);
        if (request != EXPORT) {
            if (pending == null || pending.code != request) return false;
            imports.remove(activity);
        }
        ExportPayload output = request == EXPORT ? exports.get(activity) : null;
        if (request == EXPORT) {
            if (output == null || !output.launched) return false;
            exports.remove(activity);
        }
        if (result != Activity.RESULT_OK) {
            if (output != null) output.cleanup();
            return true;
        }
        android.util.Log.i(ChromixPolicy.LOG_TAG, "US_FILE_RESULT request=" + request
                + " data=" + (data != null && data.getData() != null)
                + " clips=" + (data == null || data.getClipData() == null ? 0 : data.getClipData().getItemCount()));
        Uri uri;
        try { uri = DocumentResult.singleUri(data); }
        catch (IllegalArgumentException failure) {
            if (output != null) output.cleanup();
            if (request == IMPORT_SCRIPT) log.failure(ModuleLog.Source.SCRIPT, "", string(activity, R.string.script_import_failed), "", failure);
            ui.fileError(activity, string(activity, R.string.file_operation_failed), failure.getMessage());
            return true;
        }
        WeakReference<Activity> owner = new WeakReference<>(activity);
        Context context = activity.getApplicationContext();
        runFile(() -> {
            try {
                if (request == EXPORT) {
                    try (OutputStream stream = context.getContentResolver().openOutputStream(uri, "wt")) {
                        if (stream == null) throw new IllegalArgumentException(string(activity, R.string.could_not_write_file));
                        if (output.tempFile != null) {
                            try (InputStream in = new FileInputStream(output.tempFile)) {
                                byte[] buf = new byte[8192];
                                int read;
                                while ((read = in.read(buf)) != -1) stream.write(buf, 0, read);
                            }
                        } else {
                            stream.write(output.bytes);
                        }
                    } finally {
                        output.cleanup();
                    }
                    ui.main.post(() -> ui.toast(context, string(activity, R.string.exported)));
                } else {
                    String source;
                    ScriptStore.BackupPreview preview;
                    try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
                        if (request == IMPORT_BACKUP) {
                            preview = ScriptStore.inspectBackup(stream);
                            source = null;
                        } else {
                            source = ScriptFile.read(stream, UserScript.MAX_BYTES);
                            ScriptFile.script(source);
                            preview = null;
                        }
                    }
                    ui.main.post(() -> {
                        Activity target = owner.get();
                        if (target == null || !ui.alive(target)) return;
                        ui.attempt(target, () -> {
                            if (preview != null) {
                                BackupPage.showRestoreDialog(target, ui.dialog(target, string(activity, R.string.restore_backup_label), false), ui.material, preview, (chosenParts, mode) -> {
                                    ui.toast(target, mode == ScriptStore.RestoreMode.MERGE ? string(activity, R.string.merging_backup) : string(activity, R.string.restoring));
                                    runFile(() -> {
                                        try {
                                            store.restore(preview, chosenParts, mode);
                                            ui.main.post(() -> {
                                                if (chosenParts.contains(BackupArchive.Part.ADBLOCK)) adblock.reload(true);
                                                if (chosenParts.contains(BackupArchive.Part.CHROME)) {
                                                    ChromeNetworkPolicy.sync(store);
                                                    PlusHomepage.sync(store);
                                                    NtpShortcutsPolicy.sync(store);
                                                }
                                                ui.notifyUpdates();
                                                String verb = mode == ScriptStore.RestoreMode.MERGE ? string(activity, R.string.merged) : string(activity, R.string.resumed);
                                                ui.toast(context, verb + "：" + chosenParts.stream().map(part -> BackupPage.partTitle(activity, part)).collect(java.util.stream.Collectors.joining(", ")) + string(activity, R.string.reload_pages_to_apply));
                                            });
                                        } catch (Exception failure) {
                                            ui.main.post(() -> {
                                                if (ui.alive(target)) ui.fileError(target, string(target, R.string.restore_failed),
                                                        string(target, R.string.original_data_retained)
                                                                + DiagnosticMessages.display(ModuleStrings.forHost(target), failure.getMessage()));
                                            });
                                        }
                                    });
                                });
                            } else {
                                ui.openEditor(target, null, source);
                            }
                        });
                    });
                }
            } catch (Exception failure) {
                if (output != null) output.cleanup();
                ui.post(() -> {
                    if (request == IMPORT_SCRIPT) log.failure(ModuleLog.Source.SCRIPT, "", string(activity, R.string.script_import_failed), "", failure);
                    Activity target = owner.get();
                    if (target != null && ui.alive(target)) ui.fileError(target, string(target, R.string.file_operation_failed),
                            (request != EXPORT ? string(target, R.string.original_data_unchanged) : "")
                                    + DiagnosticMessages.display(ModuleStrings.forHost(target), failure.getMessage()));
                });
            }
        });
        return true;
    }
}
