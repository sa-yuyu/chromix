// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.os.Looper;
import android.view.ViewTreeObserver;

import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;

final class StartupFrame {
    private static final String ID = "startup_frame";
    private StartupFrame() {}

    static Runnable install(StartupDrawGate gate) {
        var handle = HookInstaller.find(ViewTreeObserver.class, "dispatchOnPreDraw", new HookInstaller.Callback(ID) {
            @Override protected void afterCall(HookInstaller.Call call) {
                if (Looper.myLooper() == Looper.getMainLooper() && !call.hasThrowable()
                        && gate.coveredFirstFrame((ViewTreeObserver) call.thisObject)
                        && Boolean.TRUE.equals(call.getResult())) call.setResult(false);
            }
        });
        return () -> {
            try {
                handle.unhook();
                HookStatus.removed(ID);
            } catch (Throwable failure) {
                HookStatus.error(ID, failure);
            }
        };
    }
}
