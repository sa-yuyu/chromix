package io.github.chromix.ui;

import io.github.chromix.core.DiagnosticMessages;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;
import io.github.chromix.BuildConfig;
import io.github.chromix.script.DocumentResult;
import io.github.chromix.script.ScriptFile;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.SearchEngineBackup;
import io.github.chromix.script.UserScript;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.NtpShortcutsPolicy;
import io.github.chromix.host.PlusHomepage;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.host.SearchEnginePolicy;
import io.github.chromix.core.BackupArchive;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Manages SAF document import/export, backup creation/restore, and log export. */
final class BackupTransferController {
    static final int IMPORT_SCRIPT = 28741;
    static final int EXPORT = 28742;
    static final int IMPORT_BACKUP = 28743;
    private static final String EXPORT_SESSION = "io.github.chromix.pending_export";
    private static final String IMPORT_SESSION = "io.github.chromix.pending_import";

    private static final java.util.Set<File> activeFiles = new java.util.HashSet<>();

    static synchronized File createExport(File cache) throws java.io.IOException {
        File[] stale = cache.listFiles(file -> file.getName().matches("chromix-backup-[0-9]+\\.zip"));
        if (stale != null) for (File file : stale) {
            if (!activeFiles.contains(file) && file.isFile()) file.delete();
        }
        File file = File.createTempFile("chromix-backup-", ".zip", cache);
        activeFiles.add(file);
        return file;
    }

    static synchronized void discardExport(File file) {
        if (file != null) { activeFiles.remove(file); file.delete(); }
    }

    private static final class ExportPayload {
        String text;
        String logFileName;
        volatile File tempFile;
        volatile boolean prepared;
        volatile Exception failure;
        boolean launched;

        ExportPayload(String text) { this.text = text; }

        void cleanup() { discardExport(tempFile); }
    }

    private static final class ImportRequest {
        final int code;
        boolean reading;
        Consumer<Activity> deliver;

        ImportRequest(int code) { this.code = code; }
    }

    private final NativeScriptUi ui;
    private final ScriptStore store;
    private final AdBlockService adblock;
    private final ModuleLog log;
    private final ExecutorService files = Executors.newSingleThreadExecutor(ReloadWorkers.named("Script-files"));
    private final HostSessions<Activity, ExportPayload> exports = new HostSessions<>();
    private final HostSessions<Activity, ImportRequest> imports = new HostSessions<>();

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
        exports.close(ExportPayload::cleanup);
        imports.close(ignored -> {});
    }

    void saveState(Activity activity, Bundle state) {
        String exportId = exports.token(activity);
        String importId = imports.token(activity);
        if (exportId != null) state.putString(EXPORT_SESSION, exportId);
        if (importId != null) state.putString(IMPORT_SESSION, importId);
    }

    void restoreState(Activity activity, Bundle state) {
        if (state == null) return;
        String exportId = state.getString(EXPORT_SESSION);
        String importId = state.getString(IMPORT_SESSION);
        exports.attach(activity, exportId);
        imports.attach(activity, importId);
        if (exportId != null) ui.post(() -> deliverExport(exportId));
        if (importId != null) ui.post(() -> deliverImport(importId));
    }

    void destroy(Activity activity) {
        ExportPayload pendingExport = exports.detach(activity, activity.isFinishing());
        if (pendingExport != null) pendingExport.cleanup();
        imports.detach(activity, activity.isFinishing());
    }

    // Reserve on the UI thread before queueing any work. All export types share one result code.
    private boolean reserve(Activity activity, ExportPayload pending) {
        if (exports.get(activity) != null) {
            ui.toast(activity, string(activity, R.string.export_in_progress));
            return false;
        }
        exports.start(activity, UUID.randomUUID().toString(), pending);
        return true;
    }

    void startBackupExport(Activity activity, EnumSet<BackupArchive.Part> selected) {
        ExportPayload pending = new ExportPayload(null);
        if (!reserve(activity, pending)) return;
        String token = exports.token(activity);
        try {
            ui.toast(activity, string(activity, R.string.preparing_backup));
            File cache = activity.getCacheDir();
            if (selected.contains(BackupArchive.Part.SEARCH_ENGINES)) {
                if (!SearchEnginePolicy.canBackupRestore()) {
                    exports.take(activity, token);
                    ui.fileError(activity, string(activity, R.string.export_failed),
                            string(activity, R.string.backup_search_engines_unavailable));
                    return;
                }
                SearchEnginePolicy.exportCustomEnginesWhenLoaded(list -> {
                    if (!exports.contains(token)) return;
                    if (list == null) {
                        exports.take(activity, token);
                        if (ui.alive(activity)) {
                            ui.fileError(activity, string(activity, R.string.export_failed),
                                    string(activity, R.string.backup_search_engines_unavailable));
                        }
                        return;
                    }
                    java.util.List<SearchEngineBackup.Entry> entries = new java.util.ArrayList<>(list.size());
                    for (SearchEnginePolicy.CustomEngine item : list) {
                        entries.add(new SearchEngineBackup.Entry(item.name(), item.keyword(), item.url()));
                    }
                    SearchEngineBackup snapshot;
                    try {
                        snapshot = SearchEngineBackup.of(entries);
                    } catch (IllegalArgumentException failure) {
                        exports.take(activity, token);
                        if (ui.alive(activity)) {
                            ui.fileError(activity, string(activity, R.string.export_failed), failure.getMessage());
                        }
                        return;
                    }
                    writeBackupExport(cache, selected, snapshot, pending, token);
                });
                return;
            }
            writeBackupExport(cache, selected, null, pending, token);
        } catch (RuntimeException failure) {
            exports.take(activity, token);
            throw failure;
        }
    }

    private void writeBackupExport(File cache, EnumSet<BackupArchive.Part> selected,
                                   SearchEngineBackup searchEngines, ExportPayload pending, String token) {
        runFile(() -> {
            File file = null;
            try {
                file = createExport(cache);
                store.backupToFile(selected, searchEngines, file);
                // close() may drop queued UI callbacks. Publish the file for cleanup first.
                pending.tempFile = file;
                ui.main.post(() -> {
                    if (!exports.contains(token)) { pending.cleanup(); return; }
                    pending.prepared = true;
                    deliverExport(token);
                });
            } catch (Exception failure) {
                discardExport(file);
                ui.main.post(() -> {
                    pending.failure = failure;
                    deliverExport(token);
                });
            }
        });
    }

    private void deliverExport(String token) {
        Activity target = exports.owner(token);
        if (target == null || !ui.alive(target)) return;
        ExportPayload pending = exports.get(target);
        if (pending.launched) return;
        if (pending.failure != null) {
            exports.take(target, token);
            ui.fileError(target, string(target, R.string.export_failed), pending.failure.getMessage());
        } else if (pending.prepared) {
            ui.attempt(target, () -> {
                if (pending.logFileName != null) launch(target, pending, pending.logFileName, "text/plain");
                else launch(target, pending, BackupPage.exportFileName(), "application/zip");
            });
        }
    }

    void exportLog(Activity activity, ModuleLog.Filter filter) {
        ExportPayload pending = new ExportPayload(null);
        if (!reserve(activity, pending)) return;
        String token = exports.token(activity);
        try {
            var strings = ModuleStrings.forHost(activity);
            String header = filter.scope() == ModuleLog.Scope.MODULE ? logEnvironment(activity) : "";
            runFile(() -> {
                try {
                    String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new java.util.Date());
                    pending.logFileName = "chromix-" + filter.scope().name().toLowerCase(Locale.ROOT) + "-" + stamp + ".log";
                    pending.text = log.exportLog(header, strings, filter);
                    pending.prepared = true;
                } catch (RuntimeException failure) {
                    pending.failure = failure;
                }
                ui.post(() -> deliverExport(token));
            });
        } catch (RuntimeException failure) {
            exports.take(activity, token);
            ui.fileError(activity, string(activity, R.string.could_not_export_log), failure.getMessage());
        }
    }

    private static String logEnvironment(Activity activity) {
        String chromeVersion = string(activity, R.string.unknown);
        try { chromeVersion = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName; }
        catch (Exception ignored) { }
        return "Module: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"
                + " | Chrome: " + chromeVersion
                + " | Android: " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")\n"
                + "Runtime: " + DiagnosticMessages.display(ModuleStrings.forHost(activity), HookStatus.runtime()) + "\n"
                + "Native DevTools: " + DiagnosticMessages.display(ModuleStrings.forHost(activity), NativeDevToolsBridge.status());
    }

    boolean export(Activity activity, String text, String name, String mime) {
        ExportPayload pending = new ExportPayload(text);
        if (!reserve(activity, pending)) return false;
        launch(activity, pending, name, mime);
        return true;
    }

    private void launch(Activity activity, ExportPayload pending, String name, String mime) {
        pending.launched = true;
        try {
            activity.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name), EXPORT);
        } catch (RuntimeException failure) {
            exports.detach(activity, true);
            pending.cleanup();
            throw failure;
        }
    }

    void selectFile(Activity activity, int request) {
        if (imports.get(activity) != null) return;
        imports.start(activity, UUID.randomUUID().toString(), new ImportRequest(request));
        try {
            activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false), request);
        } catch (RuntimeException failure) {
            imports.detach(activity, true);
            if (request == IMPORT_SCRIPT) {
                log.failure(ModuleLog.Source.SCRIPT, "", string(activity, R.string.could_not_open_file_picker), "", failure);
            }
            throw failure;
        }
    }

    boolean handleActivityResult(Activity activity, int request, int result, Intent data) {
        if (request != IMPORT_SCRIPT && request != IMPORT_BACKUP && request != EXPORT) return false;
        String importId = imports.token(activity);
        ImportRequest pending = imports.get(activity);
        if (request != EXPORT) {
            if (pending == null || pending.code != request || pending.reading) return false;
            if (result != Activity.RESULT_OK) imports.take(activity, importId);
            else pending.reading = true;
        }
        ExportPayload output = request == EXPORT ? exports.get(activity) : null;
        if (request == EXPORT) {
            if (output == null || !output.launched) return false;
            exports.detach(activity, true);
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
            else imports.take(activity, importId);
            if (request == IMPORT_SCRIPT) log.failure(ModuleLog.Source.SCRIPT, "", string(activity, R.string.script_import_failed), "", failure);
            ui.fileError(activity, string(activity, R.string.file_operation_failed), failure.getMessage());
            return true;
        }
        WeakReference<Activity> owner = new WeakReference<>(activity);
        Context context = activity.getApplicationContext();
        if (request != EXPORT) {
            runFile(() -> readImport(context, uri, importId, pending));
            return true;
        }
        runFile(() -> {
            try {
                try (OutputStream stream = context.getContentResolver().openOutputStream(uri, "wt")) {
                    if (stream == null) throw new IllegalArgumentException(string(context, R.string.could_not_write_file));
                    if (output.tempFile != null) {
                        try (InputStream in = new FileInputStream(output.tempFile)) {
                            byte[] buf = new byte[8192];
                            int read;
                            while ((read = in.read(buf)) != -1) stream.write(buf, 0, read);
                        }
                    } else {
                        stream.write(output.text.getBytes(StandardCharsets.UTF_8));
                    }
                }
                ui.post(() -> ui.toast(context, string(context, R.string.exported)));
            } catch (Exception failure) {
                ui.post(() -> {
                    Activity target = owner.get();
                    if (target != null && ui.alive(target)) ui.fileError(target, string(target, R.string.file_operation_failed),
                            DiagnosticMessages.display(ModuleStrings.forHost(target), failure.getMessage()));
                });
            } finally {
                output.cleanup();
            }
        });
        return true;
    }

    private void readImport(Context context, Uri uri, String token, ImportRequest pending) {
        Consumer<Activity> result;
        try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
            if (pending.code == IMPORT_BACKUP) {
                var preview = ScriptStore.inspectBackup(stream);
                result = target -> showRestore(target, preview);
            } else {
                String source = ScriptFile.read(stream, UserScript.MAX_BYTES);
                ScriptFile.script(source);
                result = target -> ui.openEditor(target, null, source);
            }
        } catch (Exception failure) {
            if (pending.code == IMPORT_SCRIPT)
                log.failure(ModuleLog.Source.SCRIPT, "", string(context, R.string.script_import_failed), "", failure);
            result = target -> ui.fileError(target, string(target, R.string.file_operation_failed),
                    string(target, R.string.original_data_unchanged)
                            + DiagnosticMessages.display(ModuleStrings.forHost(target), failure.getMessage()));
        }
        Consumer<Activity> deliver = result;
        ui.post(() -> {
            pending.deliver = deliver;
            deliverImport(token);
        });
    }

    private void deliverImport(String token) {
        Activity target = imports.owner(token);
        if (target == null || !ui.alive(target)) return;
        ImportRequest pending = imports.get(target);
        if (pending.deliver == null) return;
        imports.take(target, token);
        ui.attempt(target, () -> pending.deliver.accept(target));
    }

    private void showRestore(Activity target, ScriptStore.BackupPreview preview) {
        Context context = target.getApplicationContext();
        BackupPage.showRestoreDialog(target, ui.dialog(target, string(target, R.string.restore_backup), false), ui.material, preview, (chosenParts, mode) -> {
            ui.toast(target, mode == ScriptStore.RestoreMode.MERGE ? string(target, R.string.merging_backup) : string(target, R.string.restoring));
            runFile(() -> {
                try {
                    store.restore(preview, chosenParts, mode);
                    ui.main.post(() -> {
                        if (chosenParts.contains(BackupArchive.Part.ADBLOCK)) adblock.reload(true);
                        if (chosenParts.contains(BackupArchive.Part.CHROME)) {
                            ChromeNetworkPolicy.sync(store);
                            PlusHomepage.sync(store);
                            NtpShortcutsPolicy.sync(store);
                            if (store.chrome(io.github.chromix.script.ChromeFlag.BOTTOM_TOOLBAR_CUSTOM)
                                    || store.chrome(io.github.chromix.script.ChromeFlag.BOTTOM_ADDRESS_CUSTOM)) {
                                ChromeBottomBarHooks.install(ui);
                            }
                            ChromeBottomBarHooks.refreshAll(ui);
                        }
                        ui.notifyUpdates();
                        boolean restoreEngines = chosenParts.contains(BackupArchive.Part.SEARCH_ENGINES)
                                && preview.searchEngines() != null;
                        String otherParts = chosenParts.stream()
                                .filter(part -> part != BackupArchive.Part.SEARCH_ENGINES)
                                .map(part -> BackupPage.partTitle(target, part))
                                .collect(java.util.stream.Collectors.joining(string(target, R.string.script_list_separator)));
                        String result = BackupPage.restoreResult(ModuleStrings.forHost(target)::getString,
                                chosenParts, mode, otherParts);
                        if (restoreEngines) {
                            java.util.List<SearchEnginePolicy.CustomEngine> entries = new java.util.ArrayList<>();
                            for (SearchEngineBackup.Entry entry : preview.searchEngines().entries()) {
                                entries.add(new SearchEnginePolicy.CustomEngine(entry.name(), entry.keyword(), entry.url()));
                            }
                            SearchEnginePolicy.restoreCustomEnginesWhenLoaded(entries, summary -> {
                                var strings = ModuleStrings.forHost(target);
                                String engineText;
                                if (summary.unavailable()) {
                                    engineText = strings.getString(R.string.backup_search_engines_restore_unavailable);
                                } else if (summary.failed() > 0) {
                                    engineText = strings.getString(R.string.backup_search_engines_restored_with_failed,
                                            summary.added(), summary.skipped(), summary.failed());
                                } else {
                                    engineText = strings.getString(R.string.backup_search_engines_restored,
                                            summary.added(), summary.skipped());
                                }
                                ui.toast(context, result.isEmpty() ? engineText : result + "\n" + engineText);
                            });
                            return;
                        }
                        ui.toast(context, result);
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
    }
}
