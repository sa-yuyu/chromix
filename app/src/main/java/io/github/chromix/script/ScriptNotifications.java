package io.github.chromix.script;


import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.RemoteUrls;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Host-owned Android notifications. Callback tokens never travel through the web page. */
final class ScriptNotifications {
    static final String EXTRA = "io.github.chromix.notification";
    private static final String PREFIX = "chrome_userscripts:", CHANNEL = "chrome_userscripts_notifications";
    // Keep active notifications when another manager is initialized in this process.
    private static final java.util.Set<String> LIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Context context;
    private final NotificationManager manager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String dismissAction = "io.github.chromix.DISMISS_" + UUID.randomUUID();
    private final Map<String, Notice> notices = new HashMap<>();
    private final Map<String, Notice> clickedLinks = new HashMap<>();
    private final Predicate<String> enabled;
    private final BroadcastReceiver receiver;
    private final ScriptNotificationImages images = new ScriptNotificationImages();

    private static final class Notice {
        final String token = UUID.randomUUID().toString(), script, request, tag, url, zombieUrl;
        final long zombieTimeout;
        final boolean incognito;
        boolean zombie, completed;
        final WeakReference<Object> owner;
        final BiConsumer<Boolean, String> done;
        Runnable expiry, zombieExpiry, cancelImage;
        Notice(Object owner, String script, String request, String tag, String url, String zombieUrl, long zombieTimeout,
                boolean incognito, BiConsumer<Boolean, String> done) {
            this.owner = new WeakReference<>(owner); this.script = script; this.tag = tag;
            this.request = request; this.url = url; this.done = done;
            this.zombieUrl = zombieUrl; this.zombieTimeout = zombieTimeout; this.incognito = incognito;
        }
    }

    static boolean allowsZombie(boolean incognito, long zombieTimeout, boolean scriptEnabled) {
        return !incognito && zombieTimeout > 0 && scriptEnabled;
    }

    ScriptNotifications(Context context, Predicate<String> enabled) {
        this.enabled = enabled;
        this.context = context.getApplicationContext();
        manager = this.context.getSystemService(NotificationManager.class);
        if (manager == null) throw new IllegalStateException("系统通知不可用");
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "用户脚本通知", NotificationManager.IMPORTANCE_DEFAULT));
        manager.createNotificationChannel(new NotificationChannel(CHANNEL + "_silent", "用户脚本静默通知", NotificationManager.IMPORTANCE_LOW));
        for (android.service.notification.StatusBarNotification active : manager.getActiveNotifications()) {
            if (active.getTag() != null && active.getTag().startsWith(PREFIX)
                    && !LIVE.contains(active.getTag())) manager.cancel(active.getTag(), 1);
        }
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) {
                if (dismissAction.equals(intent.getAction())) finish(intent.getStringExtra(EXTRA), false);
            }
        };
        if (Build.VERSION.SDK_INT >= 33) this.context.registerReceiver(receiver, new IntentFilter(dismissAction), Context.RECEIVER_NOT_EXPORTED);
        else this.context.registerReceiver(receiver, new IntentFilter(dismissAction));
    }

    void close() {
        context.unregisterReceiver(receiver);
        for (String token : new ArrayList<>(notices.keySet())) finish(token, false);
        clickedLinks.clear(); images.close(); main.removeCallbacksAndMessages(null);
    }

    void show(Object owner, String script, String request, String scriptName, JSONObject data,
            boolean incognito, BooleanSupplier imageAuthorized, BiConsumer<Boolean, String> done) throws Exception {
        if (!manager.areNotificationsEnabled()) throw new IllegalStateException("请在 Android 设置中开启 Chrome 通知权限");
        String text = data.getString("text"), title = data.optString("title", scriptName), tag = data.optString("tag");
        if (text.isEmpty() || text.length() > 4096 || title.length() > 160 || tag.length() > 128) {
            throw new IllegalArgumentException("通知内容或标记长度无效");
        }
        String url = data.optString("url");
        if (!url.isEmpty()) url = RemoteUrls.navigationUrl(url);
        String zombieUrl = data.optString("zombieUrl");
        if (!zombieUrl.isEmpty()) zombieUrl = RemoteUrls.navigationUrl(zombieUrl);
        long zombieTimeout = data.optLong("zombieTimeout", 0);
        if (zombieTimeout < 0 || zombieTimeout > 86400000L) throw new IllegalArgumentException("离页通知保留时间必须为 0 到 24 小时");
        long timeout = data.optLong("timeout", 0);
        if (timeout < 0 || timeout > 86400000L) throw new IllegalArgumentException("通知超时必须为 0 到 24 小时");
        String channel = CHANNEL + (data.optBoolean("silent") ? "_silent" : "");
        if (manager.getNotificationChannel(channel).getImportance() == NotificationManager.IMPORTANCE_NONE) {
            throw new IllegalStateException("用户脚本通知频道已关闭");
        }
        Notice replaced = null; int count = 0;
        for (Notice notice : notices.values()) if (notice.script.equals(script)) {
            count++;
            if (!tag.isEmpty() && notice.tag.equals(tag)) replaced = notice;
        }
        if (replaced == null && (notices.size() >= 32 || count >= 8)) throw new IllegalStateException("通知数量超过上限");
        Notice notice = new Notice(owner, script, request, tag, url, zombieUrl, zombieTimeout, incognito, done);
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (launch == null) throw new IllegalStateException("无法打开 Chrome");
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        launch.putExtra(EXTRA, notice.token);
        PendingIntent click = PendingIntent.getActivity(context, notice.token.hashCode(), launch,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent dismiss = new Intent(dismissAction).setPackage(context.getPackageName()).putExtra(EXTRA, notice.token);
        PendingIntent deleted = PendingIntent.getBroadcast(context, notice.token.hashCode(), dismiss,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(context, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(text)
                .setSubText(scriptName).setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(click).setDeleteIntent(deleted).setAutoCancel(true).setOnlyAlertOnce(true);
        manager.notify(PREFIX + notice.token, 1, builder.build());
        notices.put(notice.token, notice);
        LIVE.add(PREFIX + notice.token);
        if (replaced != null) finish(replaced.token, false);
        if (timeout > 0) {
            notice.expiry = () -> finish(notice.token, false);
            main.postDelayed(notice.expiry, timeout);
        }
        String image = ScriptImageSource.address(data.optString("image"));
        if (!image.isEmpty()) notice.cancelImage = images.load(image,
                () -> notices.get(notice.token) == notice && notice.owner.get() != null
                        && imageAuthorized.getAsBoolean() && visible(notice),
                bitmap -> manager.notify(PREFIX + notice.token, 1, builder.setLargeIcon(bitmap).build()));
    }

    private boolean visible(Notice notice) {
        // Android may remove the notification before our dismiss/click intent arrives.
        for (android.service.notification.StatusBarNotification active : manager.getActiveNotifications()) {
            if ((PREFIX + notice.token).equals(active.getTag()) && active.getId() == 1) return true;
        }
        return false;
    }

    void intent(Intent intent) {
        if (intent == null) return;
        String token = intent.getStringExtra(EXTRA);
        if (token != null && notices.containsKey(token)) {
            intent.removeExtra(EXTRA); finish(token, true);
        }
    }

    private void finish(String token, boolean clicked) {
        Notice notice = notices.remove(token);
        if (notice == null) return;
        LIVE.remove(PREFIX + token);
        cancelImage(notice);
        if (notice.expiry != null) main.removeCallbacks(notice.expiry);
        if (notice.zombieExpiry != null) main.removeCallbacks(notice.zombieExpiry);
        manager.cancel(PREFIX + token, 1);
        if (notice.zombie) {
            if (clicked && !notice.zombieUrl.isEmpty() && enabled.test(notice.script)) {
                Intent open = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(notice.zombieUrl))
                        .setPackage(context.getPackageName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { context.startActivity(open); }
                catch (RuntimeException failure) { android.util.Log.w(ChromixPolicy.LOG_TAG, "无法打开离页通知链接"); }
            }
            return; // The old document never receives a zombie click.
        }
        if (clicked && !notice.url.isEmpty()) {
            clickedLinks.put(token, notice);
            main.postDelayed(() -> clickedLinks.remove(token), 30000);
        }
        // The callback uses a weak session reference, so notices cannot retain discarded documents.
        complete(notice, clicked, clicked && !notice.url.isEmpty() ? token : "");
    }

    String consumeLink(Object owner, String script, String token) {
        Notice notice = clickedLinks.get(token);
        if (notice == null || notice.owner.get() != owner || !notice.script.equals(script)) throw new IllegalArgumentException("通知点击已失效");
        clickedLinks.remove(token); return notice.url;
    }

    void remove(Object owner, String script, String request) {
        for (Notice notice : notices.values()) {
            // Request numbers repeat across documents. A script cannot remove a different owner's notice.
            if (notice.owner.get() == owner && notice.script.equals(script) && notice.request.equals(request)) {
                finish(notice.token, false);
                return;
            }
        }
        // Missing, expired or replaced handles are already removed; never target their replacement.
    }

    void leave(Object owner, boolean destroy) {
        for (Notice notice : new ArrayList<>(notices.values())) if (notice.owner.get() == owner) {
            cancelImage(notice);
            if (notice.zombie) continue; // Closing a suspended page must not extend its deadline.
            if (allowsZombie(notice.incognito, notice.zombieTimeout, enabled.test(notice.script))) {
                notice.zombie = true;
                // An existing explicit timeout still wins if it expires first.
                notice.zombieExpiry = () -> finish(notice.token, false);
                main.postDelayed(notice.zombieExpiry, notice.zombieTimeout);
                complete(notice, false, "");
            } else finish(notice.token, false);
        }
    }

    private static void complete(Notice notice, boolean clicked, String link) {
        if (!notice.completed) { notice.completed = true; notice.done.accept(clicked, link); }
    }

    private static void cancelImage(Notice notice) {
        if (notice.cancelImage != null) { notice.cancelImage.run(); notice.cancelImage = null; }
    }

    void prune(Predicate<String> enabled, boolean incognitoAllowed) {
        for (Notice notice : new ArrayList<>(notices.values())) {
            if ((!notice.zombie && notice.owner.get() == null)
                    || (notice.incognito && !incognitoAllowed)
                    || !enabled.test(notice.script) || !this.enabled.test(notice.script)) finish(notice.token, false);
        }
        clickedLinks.values().removeIf(notice -> notice.owner.get() == null
                || (notice.incognito && !incognitoAllowed)
                || !enabled.test(notice.script));
    }
}
