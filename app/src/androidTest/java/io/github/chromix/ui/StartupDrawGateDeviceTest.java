// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.view.View;

public final class StartupDrawGateDeviceTest extends InstrumentationTestCase {
    private long deadline;
    private final StartupDrawGate gate = new StartupDrawGate(new Handler(Looper.getMainLooper()), () -> deadline);

    // dispatchOnPreDraw returns true when a listener cancels the frame.
    public void testCacheHitDoesNotCancelOrRearm() throws Throwable {
        runTestOnUiThread(() -> {
            View view = new View(getInstrumentation().getTargetContext());
            gate.watch(view);
            assertFalse(view.getViewTreeObserver().dispatchOnPreDraw());
            deadline = SystemClock.uptimeMillis() + 5000;
            assertFalse(view.getViewTreeObserver().dispatchOnPreDraw());
        });
    }

    public void testMissReleasesAfterCompletionOrFailure() throws Throwable {
        runTestOnUiThread(() -> {
            View view = new View(getInstrumentation().getTargetContext());
            gate.watch(view);
            deadline = SystemClock.uptimeMillis() + 5000;
            assertTrue(view.getViewTreeObserver().dispatchOnPreDraw());
            assertTrue(view.getViewTreeObserver().dispatchOnPreDraw());
            deadline = 0;
            assertFalse(view.getViewTreeObserver().dispatchOnPreDraw());
            deadline = SystemClock.uptimeMillis() + 5000;
            assertFalse(view.getViewTreeObserver().dispatchOnPreDraw());
        });
    }

    public void testWindowReplacementPauseAndDeadline() throws Throwable {
        runTestOnUiThread(() -> {
            View first = new View(getInstrumentation().getTargetContext());
            View next = new View(getInstrumentation().getTargetContext());
            deadline = SystemClock.uptimeMillis() + 5000;
            gate.watch(first);
            assertTrue(first.getViewTreeObserver().dispatchOnPreDraw());
            gate.watch(next);
            gate.release(first);
            assertFalse(first.getViewTreeObserver().dispatchOnPreDraw());
            assertTrue(next.getViewTreeObserver().dispatchOnPreDraw());
            gate.release(next);
            assertFalse(next.getViewTreeObserver().dispatchOnPreDraw());
            gate.watch(next);
            deadline = SystemClock.uptimeMillis();
            assertFalse(next.getViewTreeObserver().dispatchOnPreDraw());
        });
    }
}
