package io.github.chromix.ui;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import io.github.chromix.host.ChromeHostResolver;

/** Suppress only the initial empty document label while a new tab is being prepared. */
public final class HomepagePlaceholder implements ViewTreeObserver.OnPreDrawListener, Runnable {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static HomepagePlaceholder active;
    private final Activity activity;
    private final Object tab;
    private final TextView bar;
    private final ViewTreeObserver tree;
    private boolean hidden;

    private HomepagePlaceholder(Activity activity, Object tab, TextView bar) {
        this.activity = activity;
        this.tab = tab;
        this.bar = bar;
        tree = bar.getViewTreeObserver();
    }

    public static void cancel() {
        if (active != null) active.run();
    }

    public static void watch(Activity activity, Object tab, long waitMs) {
        cancel();
        if (activity == null || !ChromeHostResolver.has("activity_tab")) return;
        int id = activity.getResources().getIdentifier("url_bar", "id", activity.getPackageName());
        if (id == 0) return;
        View view = activity.findViewById(id);
        if (!(view instanceof TextView text) || !text.isAttachedToWindow()) return;
        HomepagePlaceholder observer = new HomepagePlaceholder(activity, tab, text);
        observer.tree.addOnPreDrawListener(observer);
        active = observer;
        main.postDelayed(observer, waitMs + 250);
    }

    @Override public boolean onPreDraw() {
        // External intents can briefly take window focus during the first draw.
        // Only editing the address bar itself should cancel suppression.
        if (active != this || !bar.isAttachedToWindow() || bar.hasFocus()) {
            run();
        } else if ("about:blank".contentEquals(bar.getText())) {
            if (!isCurrentTab()) {
                run();
            } else if (!hidden && bar.getAlpha() == 1f) {
                hidden = true;
                bar.setAlpha(0f);
            }
        } else if (hidden) {
            run();
        }
        return true;
    }

    private boolean isCurrentTab() {
        try { return ChromeHostResolver.call("activity_tab", activity) == tab; }
        catch (RuntimeException | LinkageError unavailable) { return false; }
    }

    @Override public void run() {
        if (active == this) active = null;
        main.removeCallbacks(this);
        if (tree.isAlive()) tree.removeOnPreDrawListener(this);
        if (hidden && bar.getAlpha() == 0f) bar.setAlpha(1f);
        hidden = false;
    }
}
