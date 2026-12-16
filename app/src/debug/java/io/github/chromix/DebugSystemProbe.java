package io.github.chromix;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

/** Main-thread checks for the current localhost fixture. Never export notification or clipboard data. */
final class DebugSystemProbe {
    private final Handler main = new Handler(Looper.getMainLooper());
    private String owner;
    private ClipData previous;

    String check(Context context, String key, String role) {
        String prefix = "cx-" + key + "-";
        if (role.startsWith("clip_")) {
            return clipboard(context.getSystemService(ClipboardManager.class), prefix, role);
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return "disabled";
        StatusBarNotification found = null;
        String state = "empty";
        for (StatusBarNotification item : manager.getActiveNotifications()) {
            if (item.getId() != 1 || !context.getPackageName().equals(item.getPackageName())) continue;
            String text = String.valueOf(item.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT));
            if (!text.startsWith(prefix)) continue;
            if (found != null) return "duplicate";
            found = item;
            state = text.substring(prefix.length());
            if (!state.matches("first|second|timeout|click|leave")) return "unexpected";
        }
        if (role.equals("notice_state")) return state;
        if (!role.equals("notice_click") || found == null || !state.equals("click")) return "rejected";
        PendingIntent action = found.getNotification().contentIntent;
        if (action == null || !context.getPackageName().equals(action.getCreatorPackage())) return "rejected";
        try {
            action.send();
            return "sent";
        } catch (PendingIntent.CanceledException expired) {
            return "expired";
        }
    }

    private String clipboard(ClipboardManager clipboard, String prefix, String role) {
        if (role.equals("clip_begin")) {
            if (owner != null) return "busy";
            ClipData before = clipboard.getPrimaryClip();
            if (before == null && clipboard.hasPrimaryClip()) return "unavailable";
            previous = before;
            owner = prefix;
            main.postDelayed(() -> {
                if (prefix.equals(owner)) {
                    try { clipboard(clipboard, prefix, "clip_restore"); }
                    catch (RuntimeException ignored) { previous = null; owner = null; }
                }
            }, 45000);
            return "ok";
        }
        if (!prefix.equals(owner)) return "unowned";
        ClipData clip = clipboard.getPrimaryClip();
        String value = prefix + "中文 😀";
        boolean plain = false, html = false;
        if (clip != null && clip.getItemCount() == 1) {
            ClipData.Item item = clip.getItemAt(0);
            plain = clip.getDescription().hasMimeType("text/plain") && item.getHtmlText() == null
                    && TextUtils.equals(value, item.getText());
            html = clip.getDescription().hasMimeType("text/html") && ("<b>" + value + "</b>").equals(item.getHtmlText());
        }
        if (role.equals("clip_restore")) {
            try {
                if (!plain && !html) return "changed";
                if (previous == null) clipboard.clearPrimaryClip();
                else clipboard.setPrimaryClip(previous);
                return "ok";
            } finally {
                previous = null;
                owner = null;
            }
        }
        return (role.equals("clip_text") ? plain : html) ? "ok" : "mismatch";
    }
}
