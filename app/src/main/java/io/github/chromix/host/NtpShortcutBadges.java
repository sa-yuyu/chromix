package io.github.chromix.host;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** Chrome can defer rendering until a tab becomes visible and reuse tiles on the next render. */
final class NtpShortcutBadges {
    private final WeakHashMap<ImageView, Integer> hidden = new WeakHashMap<>();
    private int layoutId, badgeId, titleId;
    private final WeakHashMap<Activity, ViewTreeObserver.OnGlobalLayoutListener> observers = new WeakHashMap<>();

    void observe(Activity activity) {
        if (activity == null || observers.containsKey(activity)) return;
        Class<?> type = activity.getClass();
        while (type != null && !type.getName().equals("org.chromium.chrome.browser.ChromeTabbedActivity")) {
            type = type.getSuperclass();
        }
        if (type == null) return;
        if (layoutId == 0) {
            var res = activity.getResources();
            String pkg = activity.getPackageName();
            layoutId = res.getIdentifier("mv_tiles_layout", "id", pkg);
            badgeId = res.getIdentifier("pinned_shortcut_badge", "id", pkg);
            titleId = res.getIdentifier("tile_view_title", "id", pkg);
        }
        if (layoutId == 0 || badgeId == 0 || titleId == 0) return;
        View root = activity.getWindow().getDecorView();
        var ref = new WeakReference<>(root);
        ViewTreeObserver.OnGlobalLayoutListener listener = () -> {
            View decor = ref.get();
            if (decor != null && decor.findViewById(layoutId) instanceof ViewGroup tiles) {
                hide(tiles, badgeId, titleId);
            }
        };
        observers.put(activity, listener);
        root.getViewTreeObserver().addOnGlobalLayoutListener(listener);
        listener.onGlobalLayout();
    }

    void stop(Activity activity) {
        var listener = observers.remove(activity);
        if (listener == null) return;
        var tree = activity.getWindow().getDecorView().getViewTreeObserver();
        if (tree.isAlive()) tree.removeOnGlobalLayoutListener(listener);
    }

    void hide(ViewGroup tiles, int badgeId, int titleId) {
        for (int i = 0; i < tiles.getChildCount(); i++) {
            View tile = tiles.getChildAt(i);
            if (!(tile.findViewById(badgeId) instanceof ImageView pin)
                    || pin.getVisibility() != View.VISIBLE
                    || !(tile.findViewById(titleId) instanceof TextView title)
                    || pin.getParent() != title.getParent()) continue;
            hidden.putIfAbsent(pin, title.getGravity());
            pin.setVisibility(View.GONE);
            title.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        }
    }

    void restore(int titleId) {
        hidden.forEach((pin, gravity) -> {
            if (pin.getVisibility() != View.GONE || !(pin.getParent() instanceof ViewGroup parent)
                    || !(parent.findViewById(titleId) instanceof TextView title)) return;
            title.setGravity(gravity);
            pin.setVisibility(View.VISIBLE);
        });
        hidden.clear();
    }

    void close() {
        for (Activity activity : new java.util.ArrayList<>(observers.keySet())) stop(activity);
        restore(titleId);
    }
}
