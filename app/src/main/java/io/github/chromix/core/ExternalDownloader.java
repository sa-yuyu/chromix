package io.github.chromix.core;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import java.text.Collator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Android has no downloader category: discover exported activities that accept web file links. */
public final class ExternalDownloader {
    public record App(String packageName, String name) { }
    // File-download MIME types for discovery (avoid listing generic browsers/web viewers).
    private static final String[] DISCOVERY_TYPES = {
            "application/octet-stream", "application/zip", "application/vnd.android.package-archive"
    };
    private static final String[] TYPES = {"application/octet-stream", "application/zip", null};
    private ExternalDownloader() { }

    public static boolean systemTarget(String target) {
        return target.isEmpty() || target.equals("com.android.providers.downloads.ui")
                || target.equals("com.android.providers.downloads");
    }
    public static String effectiveTarget(Context context, String target) {
        if (systemTarget(target) || context.getPackageName().equals(target)) return "";
        try {
            return context.getPackageManager().getApplicationInfo(target, 0).enabled ? target : "";
        } catch (PackageManager.NameNotFoundException missing) { return ""; }
    }

    private static Intent intent(String url, String mime, String target) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        if (mime == null) intent.setData(Uri.parse(url));
        else intent.setDataAndType(Uri.parse(url), mime);
        if (target != null) intent.setPackage(target);
        return intent;
    }
    private static boolean available(Context context, ActivityInfo info) {
        return info != null && info.enabled && info.exported && info.applicationInfo.enabled
                && !context.getPackageName().equals(info.packageName)
                && (info.permission == null || context.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED);
    }
    public static List<App> applications(Context context) {
        PackageManager packages = context.getPackageManager();
        LinkedHashMap<String, App> apps = new LinkedHashMap<>();
        for (String scheme : new String[]{"https", "http"}) for (String mime : DISCOVERY_TYPES) {
            for (ResolveInfo result : packages.queryIntentActivities(
                    intent(scheme + "://example.com/download.zip", mime, null), PackageManager.MATCH_DEFAULT_ONLY)) {
                ActivityInfo info = result.activityInfo;
                if (!available(context, info) || systemTarget(info.packageName)
                        || apps.containsKey(info.packageName)) continue;
                apps.put(info.packageName, new App(info.packageName,
                        packages.getApplicationLabel(info.applicationInfo).toString()));
            }
        }
        List<App> result = new ArrayList<>(apps.values());
        Collator collator = Collator.getInstance();
        result.sort((one, two) -> collator.compare(one.name, two.name));
        result.add(0, new App("", "系统下载器"));
        result.add(0, new App(context.getPackageName(), "Chrome"));
        return result;
    }
    public static Intent launchIntent(Context context, String target) {
        if (context.getPackageName().equals(target)) return null;
        if (systemTarget(target)) {
            Intent intent = new Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS);
            return intent.resolveActivity(context.getPackageManager()) == null ? null : intent;
        }
        // Launch the app's existing task; never manufacture a download URL to reach its UI.
        return context.getPackageManager().getLaunchIntentForPackage(target);
    }
    public static Intent resolve(Context context, String target, String address, String userAgent) {
        if (target.isEmpty() || context.getPackageName().equals(target)) return null;
        for (String mime : TYPES) {
            Intent intent = intent(address, mime, target);
            for (ResolveInfo result : context.getPackageManager().queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)) {
                ActivityInfo info = result.activityInfo;
                if (!available(context, info)) continue;
                // Explicitly target the selected receiver; never transfer browser cookies or credentials.
                intent.setComponent(new ComponentName(info.packageName, info.name));
                if (userAgent != null) {
                    android.os.Bundle headers = new android.os.Bundle();
                    headers.putString("User-Agent", userAgent);
                    intent.putExtra(android.provider.Browser.EXTRA_HEADERS, headers);
                }
                return intent;
            }
        }
        return null;
    }
}
