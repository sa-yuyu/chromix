package io.github.chromix.ui;

import io.github.chromix.script.ChromeFlag;
import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;





import io.github.chromix.script.ScriptInstallLink;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.core.DownloadRequest;
import io.github.chromix.core.ExternalDownloader;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.SystemDownloader;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/** Handles Chrome's custom/system downloader preference and download handoff. */
final class ExternalDownloaderController {
    private final NativeScriptUi ui;
    private final ScriptStore store;
    private final ExecutorService network;
    private final ModuleLog log;

    ExternalDownloaderController(NativeScriptUi ui, ScriptStore store, ExecutorService network, ModuleLog log) {
        this.ui = ui;
        this.store = store;
        this.network = network;
        this.log = log;
    }

    static NativePreferences.DropDown.Option option(Activity activity, ExternalDownloader.App app, android.graphics.drawable.Drawable icon) {
        String pkg = app.packageName();
        String subtitle = activity.getPackageName().equals(pkg) ? string(activity, R.string.use_chrome_downloads)
                : pkg.isEmpty() ? string(activity, R.string.use_the_system_download_service)
                : pkg;
        String name = activity.getPackageName().equals(pkg) ? string(activity, R.string.chrome_downloader)
                : pkg.isEmpty() ? string(activity, R.string.system_downloader) : app.name();
        return new NativePreferences.DropDown.Option(name, subtitle, icon);
    }

    final class Choice {
        final ChromeSettingsPages.Page page;
        final NativePreferences.DropDown dropdown;
        final List<ExternalDownloader.App> apps = new ArrayList<>();
        final java.util.Map<String, android.graphics.drawable.Drawable> icons = new java.util.HashMap<>();
        boolean loading;


        Choice(ChromeSettingsPages.Page page, NativePreferences prefs, Object parent) {
            this.page = page;

            apps.add(new ExternalDownloader.App(page.activity.getPackageName(), "Chrome"));
            apps.add(new ExternalDownloader.App("", string(page.activity, R.string.system_downloader)));
            dropdown = prefs.dropdown(parent, string(page.activity, R.string.default_downloader), position -> {
                if (position < 0 || position >= apps.size()) return;
                String target = apps.get(position).packageName();
                boolean enabled = !page.activity.getPackageName().equals(target);
                ui.attempt(page.activity, () -> store.selectDownloader(enabled ? target : "", enabled));
                sync();
            });
            dropdown.dialogSubtitle(string(page.activity, R.string.choose_an_app_to_handle_downloads));
            prefs.toggle(parent, string(page.activity, R.string.confirm_before_download), string(page.activity, R.string.confirm_download_summary),
                    () -> store.chrome(ChromeFlag.CONFIRM_DOWNLOAD),
                    checked -> store.setChrome(ChromeFlag.CONFIRM_DOWNLOAD, checked));
        }

        void sync() {

            List<NativePreferences.DropDown.Option> options = new ArrayList<>();
            String chromePkg = page.activity.getPackageName();
            String selected = store.externalDownloaderEnabled()
                    ? ExternalDownloader.effectiveTarget(page.activity, store.externalDownloader())
                    : chromePkg;
            int index = selected.equals(chromePkg) ? 0 : 1;
            for (int i = 0; i < apps.size(); i++) {
                ExternalDownloader.App app = apps.get(i);
                String pkg = app.packageName();
                options.add(option(page.activity, app, icons.get(pkg)));
                if (selected.equals(pkg)) index = i;
            }
            dropdown.options(options, index);
        }

        void refresh() {
            sync();
            if (loading) return;
            loading = true;
            ui.runFile(() -> {
                try {
                    List<ExternalDownloader.App> found = ExternalDownloader.applications(page.activity);
                    android.content.pm.PackageManager pm = page.activity.getPackageManager();
                    java.util.Map<String, android.graphics.drawable.Drawable> loadedIcons = new java.util.HashMap<>();
                    for (ExternalDownloader.App app : found) {
                        String pkg = app.packageName();
                        if (pkg.isEmpty()) continue;
                        try { loadedIcons.put(pkg, pm.getApplicationIcon(pkg)); }
                        catch (Exception ignored) { }
                    }
                    ui.post(() -> {
                        loading = false;
                        if (!ui.alive(page.activity) || page.leaving) return;
                        apps.clear();
                        apps.addAll(found);
                        icons.clear();
                        icons.putAll(loadedIcons);
                        sync();
                    });
                } catch (RuntimeException failure) {
                    log.failure(ModuleLog.Source.MODULE, "download_apps", string(page.activity, R.string.could_not_load_download_apps), "", failure);
                    ui.post(() -> loading = false);
                }
            });
        }
    }

    private static boolean isActiveTabIncognito(Activity activity) {
        if (!ChromeHostResolver.ready()) return false;
        try {
            Object tab = ChromeHost.activeTab(activity);
            if (tab == null) return false;
            Object contents = HostReflection.callMethod(tab, "getWebContents");
            return contents != null ? ChromeHost.incognito(contents)
                    : Boolean.TRUE.equals(HostReflection.callMethod(tab, "isIncognito"));
        } catch (Exception | LinkageError unavailable) {
            return false;
        }
    }

    boolean openDownloaderDownloads(Activity activity) {
        if (!ui.alive(activity)) return false;
        try {
            if (!store.externalDownloaderEnabled()) return false;
            if (!store.incognitoDownloader() && isActiveTabIncognito(activity)) return false;
            String target = ExternalDownloader.effectiveTarget(activity, store.externalDownloader());
            Intent intent = ExternalDownloader.launchIntent(activity, target);
            if (intent == null) {
                ui.toast(activity, string(activity, R.string.downloader_unavailable_showing_chrome_downloads));
                return false;
            }
            activity.startActivity(intent);
        } catch (RuntimeException failure) {
            log.failure(ModuleLog.Source.MODULE, "download_home", string(activity, R.string.could_not_open_downloader_showing_chrome_downloads), "", failure);
            return false;
        }
        // Launch accepted: later diagnostics must not also open Chrome's download manager.
        return true;
    }

    boolean externalDownload(Object sourceTab, Object contents, String url, String method, String userAgent) {
        if (ui.isClosed()) return false;
        String address = DownloadRequest.address(url, method);
        if (address == null || ScriptInstallLink.address(address) != null) return false;
        boolean incognito = false;
        try {
            boolean external = store.externalDownloaderEnabled();
            boolean confirm = store.chrome(ChromeFlag.CONFIRM_DOWNLOAD);
            if (!external && (!confirm || (!NativeDevToolsBridge.downloadInstalled()
                    && !ChromeHostResolver.has("download_in_chrome")))) return false;
            String configured = store.externalDownloader();
            if (contents == null || ChromeHost.destroyed(contents)) return false;
            incognito = ChromeHost.incognito(contents);
            if (incognito && !store.incognitoDownloader()) return false;
            final boolean isIncognito = incognito;
            Activity activity = ChromeHost.activity(contents);
            if (activity == null) return false;
            String target = external ? ExternalDownloader.effectiveTarget(activity, configured) : activity.getPackageName();
            String detail = downloadDetail(activity, target, address, method);
            if (!ui.foregroundContents(activity, sourceTab, contents) || !activity.hasWindowFocus()) {
                if (!isIncognito) {
                    log.diagnostic(ModuleLog.Source.MODULE, string(activity, R.string.external_downloader), string(activity, R.string.use_chrome), detail + string(activity, R.string.reason_the_source_tab_or_window_lost_focus));
                }
                return false;
            }
            if (!configured.isEmpty() && target.isEmpty() && !ExternalDownloader.systemTarget(configured)) {
                detail += string(activity, R.string.fallback_the_app_was_removed_or_disabled);
            }
            if (confirm) {
                return new DownloadConfirmation(ui, activity, address, target,
                        () -> ui.foregroundContents(activity, sourceTab, contents) && !ChromeHost.destroyed(contents), selected -> {
                    if (activity.getPackageName().equals(selected)) {
                        var download = ChromeHostResolver.require("download_in_chrome");
                        Object delegate = HostReflection.newInstance(download.getDeclaringClass(), sourceTab, null, null, null);
                        ChromeHostResolver.call("download_in_chrome", delegate, address);
                        return true;
                    }
                    return handoff(activity, selected, address, userAgent, downloadDetail(activity, selected, address, method), true, isIncognito);
                }).show();
            }
            return handoff(activity, target, address, userAgent, detail, false, isIncognito);
        } catch (Exception failure) {
            if (!incognito) {
                log.warnFailure(ModuleLog.Source.MODULE, "external_download", "下载转交失败，保留 Chrome 下载", "", failure);
            }
            return false;
        }
    }

    private String downloadDetail(Activity activity, String target, String address, String method) {
        return string(activity, R.string.target_app) + (target.isEmpty() ? string(activity, R.string.system_downloader) : target)
                + string(activity, R.string.request_url) + ModuleLog.safeOrigin(address)
                + string(activity, R.string.method) + method + string(activity, R.string.sent_the_original_encoded_url_and_query_without);
    }

    private boolean handoff(Activity activity, String target, String address, String userAgent, String detail, boolean confirmed, boolean incognito) {
        if (target.isEmpty()) return enqueueSystemDownload(activity, address, detail, userAgent, confirmed, incognito);
        Intent intent = ExternalDownloader.resolve(activity, target, address, userAgent);
        if (intent == null && confirmed) return false;
        if (intent == null) return enqueueSystemDownload(activity, address,
                detail + string(activity, R.string.fallback_the_app_cannot_open_links), userAgent, confirmed, incognito);
        detail += string(activity, R.string.handler) + intent.getComponent().flattenToShortString()
                + string(activity, R.string.mime_label) + (intent.getType() == null ? string(activity, R.string.unspecified) : intent.getType());
        try { activity.startActivity(intent); }
        catch (android.content.ActivityNotFoundException removed) {
            if (confirmed) return false;
            return enqueueSystemDownload(activity, address, detail + string(activity, R.string.fallback_the_app_is_unavailable), userAgent, confirmed, incognito);
        }
        catch (RuntimeException failure) {
            if (confirmed) return false;
            if (!incognito) {
                log.warnFailure(ModuleLog.Source.MODULE, "external_download", string(activity, R.string.could_not_start_downloader_using_chrome), detail, failure);
            }
            ui.toast(activity, string(activity, R.string.could_not_open_downloader_continuing_in_chrome));
            return false;
        }
        // Delivery already succeeded; logging failure must not also start Chrome's download.
        if (!incognito) {
            try {
                log.diagnostic(ModuleLog.Source.MODULE, string(activity, R.string.external_downloader), string(activity, R.string.link_handed_off), detail
                        + string(activity, R.string.android_accepted_the_request_the_target_app_handles));
            } catch (RuntimeException ignored) { }
        }
        return true;
    }

    private boolean enqueueSystemDownload(Activity activity, String address, String detail, String userAgent, boolean confirmed, boolean incognito) {
        if (!SystemDownloader.available(activity)) {
            if (!incognito) {
                log.warnFailure(ModuleLog.Source.MODULE, "system_download", string(activity, R.string.download_service_unavailable_using_chrome), detail,
                        new IllegalStateException(string(activity, R.string.system_download_service_unavailable)));
            }
            if (!confirmed) ui.toast(activity, string(activity, R.string.downloader_unavailable_continuing_in_chrome));
            return false;
        }
        Context appContext = activity.getApplicationContext();
        if (!SystemDownloader.needsMetadataProbe(address)) {
            SystemDownloader.Task task;
            try {
                task = SystemDownloader.enqueue(appContext, address, SystemDownloader.Metadata.empty(address), userAgent);
            } catch (RuntimeException failure) {
                if (!incognito) {
                    log.warnFailure(ModuleLog.Source.MODULE, "system_download", string(activity, R.string.could_not_create_download_using_chrome), detail, failure);
                }
                if (!confirmed) ui.toast(activity, string(activity, R.string.could_not_create_download_continuing_in_chrome));
                return false;
            }
            try {
                if (!incognito) {
                    log.diagnostic(ModuleLog.Source.MODULE, string(activity, R.string.system_downloader), string(activity, R.string.download_queued), detail
                            + string(activity, R.string.service_android_downloadmanager_download_id) + task.id()
                            + string(activity, R.string.saved_to_download) + task.filename());
                }
                ui.toast(activity, string(activity, R.string.added_to_system_downloads) + task.filename());
            } catch (RuntimeException ignored) { }
            return true;
        }
        String systemDownloaderTitle = string(activity, R.string.system_downloader);
        String downloadQueuedStatus = string(activity, R.string.download_queued);
        String enqueueErrorMsg = string(activity, R.string.could_not_create_system_download);
        String serviceIdPrefix = string(activity, R.string.service_android_downloadmanager_download_id);
        String savedToPrefix = string(activity, R.string.saved_to_download);
        String dispositionNote = string(activity, R.string.filename_from_content_disposition);
        String addedPrefix = string(activity, R.string.added_to_system_downloads);
        WeakReference<Activity> activityRef = new WeakReference<>(activity);
        try {
            network.execute(() -> {
                SystemDownloader.Metadata metadata = SystemDownloader.probeMetadata(address, userAgent);
                SystemDownloader.Task task;
                try {
                    task = SystemDownloader.enqueue(appContext, address, metadata, userAgent);
                } catch (RuntimeException failure) {
                    if (!incognito) {
                        log.failure(ModuleLog.Source.MODULE, "system_download", enqueueErrorMsg, detail, failure);
                    }
                    ui.post(() -> {
                        Activity host = activityRef.get();
                        ui.toast(host != null && ui.alive(host) ? host : appContext, enqueueErrorMsg);
                    });
                    return;
                }
                // Once enqueue succeeds, presentation/logging must never fail the download.
                try {
                    if (!incognito) {
                        String extra = serviceIdPrefix + task.id()
                                + savedToPrefix + task.filename();
                        if (metadata.contentDisposition() != null && !metadata.contentDisposition().isEmpty()) {
                            extra += dispositionNote;
                        }
                        log.diagnostic(ModuleLog.Source.MODULE, systemDownloaderTitle, downloadQueuedStatus, detail + extra);
                    }
                    ui.post(() -> {
                        Activity host = activityRef.get();
                        ui.toast(host != null && ui.alive(host) ? host : appContext, addedPrefix + task.filename());
                    });
                } catch (RuntimeException ignored) { }
            });
        } catch (RuntimeException failure) {
            if (!incognito) {
                log.warnFailure(ModuleLog.Source.MODULE, "system_download", string(activity, R.string.could_not_schedule_download_using_chrome), detail, failure);
            }
            if (!confirmed) ui.toast(activity, string(activity, R.string.downloader_unavailable_continuing_in_chrome));
            return false;
        }
        return true;
    }
}
