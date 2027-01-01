// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.util.function.LongSupplier;

/** Main thread only. Leave Chrome's own draw blockers and navigation untouched. */
final class StartupDrawGate implements ViewTreeObserver.OnPreDrawListener, Runnable {
    private final Handler main;
    private final LongSupplier deadline;
    private WeakReference<View> decor = new WeakReference<>(null);
    private boolean waiting;
    private Runnable clearSplash;
    private Runnable removeSplash;

    StartupDrawGate(Handler main, LongSupplier deadline) {
        this.main = main;
        this.deadline = deadline;
    }

    void watch(Activity activity) {
        Intent intent = activity.getIntent();
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())) {
            // External navigations need the first render to finish early script setup.
            // On older Android versions leave the external launch unobstructed.
            if (Build.VERSION.SDK_INT >= 31 && deadline.getAsLong() > SystemClock.uptimeMillis()) {
                run();
                Splash.install(activity, this);
            }
            return;
        }
        watch(activity.getWindow().getDecorView());
    }

    @androidx.annotation.RequiresApi(31)
    private static final class Splash {
        static void install(Activity activity, StartupDrawGate gate) {
            var screen = activity.getSplashScreen();
            View owner = activity.getWindow().getDecorView();
            screen.setOnExitAnimationListener(view -> {
                if (gate.decor.get() != owner || gate.deadline.getAsLong() <= SystemClock.uptimeMillis()) {
                    view.remove();
                    return;
                }
                view.setClickable(true);
                gate.removeSplash = view::remove;
            });
            gate.decor = new WeakReference<>(owner);
            gate.clearSplash = screen::clearOnExitAnimationListener;
            gate.waiting = gate.main.postAtTime(gate, gate.deadline.getAsLong());
            if (!gate.waiting) gate.run();
        }
    }

    void watch(View view) {
        if (decor.get() == view) return;
        run();
        view.getViewTreeObserver().addOnPreDrawListener(this);
        decor = new WeakReference<>(view);
    }

    void release(View view) {
        if (decor.get() == view) run();
    }

    @Override public boolean onPreDraw() {
        // Resolve at draw time: the worker may finish checking the cache after onResume.
        long until = deadline.getAsLong();
        if (decor.get() == null || until <= SystemClock.uptimeMillis()) {
            run();
            return true;
        }
        if (!waiting) {
            waiting = main.postAtTime(this, until);
            if (!waiting) {
                run();
                return true;
            }
        }
        return false;
    }

    @Override public void run() {
        View view = decor.get();
        decor.clear();
        if (waiting) main.removeCallbacks(this);
        boolean redraw = waiting;
        waiting = false;
        if (clearSplash != null) {
            Runnable clear = clearSplash;
            Runnable remove = removeSplash;
            clearSplash = removeSplash = null;
            try {
                clear.run();
            } finally {
                if (remove != null) remove.run();
            }
            return;
        }
        if (view == null) return;
        // The floating observer is merged into the window's observer on attachment.
        ViewTreeObserver tree = view.getViewTreeObserver();
        if (tree.isAlive()) tree.removeOnPreDrawListener(this);
        if (redraw) view.invalidate();
    }
}
