// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.app.Activity;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;

public final class StartupInitializationDeviceTest extends InstrumentationTestCase {
    public static final class Window extends Activity {
        boolean destroyed, finishing;
        int calls;
        @Override public boolean isDestroyed() { return destroyed; }
        @Override public boolean isFinishing() { return finishing; }
        public void drawn() { calls++; }
    }

    private static StartupInitialization.Pending pending(long delay) {
        try {
            return new StartupInitialization.Pending(SystemClock.uptimeMillis() + delay, Window.class.getMethod("drawn"));
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    public void testDuplicateNotificationAndCompetingReleases() throws Throwable {
        runTestOnUiThread(() -> {
            var pending = pending(5000);
            Window first = new Window(), second = new Window();
            assertTrue(pending.defer(first));
            assertTrue(pending.defer(first));
            assertTrue(pending.defer(second));
            assertEquals(0, first.calls);
            pending.resume();
            pending.resume();
            assertEquals(1, first.calls);
            assertEquals(1, second.calls);
            assertFalse(pending.defer(first));
        });
    }

    public void testDestroyedAndFinishingWindowsDoNotTransferToReplacement() throws Throwable {
        runTestOnUiThread(() -> {
            var pending = pending(5000);
            Window old = new Window(), exiting = new Window(), replacement = new Window();
            assertTrue(pending.defer(old));
            assertTrue(pending.defer(exiting));
            old.destroyed = true;
            exiting.finishing = true;
            assertFalse(pending.defer(old));
            assertFalse(pending.defer(exiting));
            assertTrue(pending.defer(replacement));
            pending.resume();
            assertEquals(0, old.calls);
            assertEquals(0, exiting.calls);
            assertEquals(1, replacement.calls);
        });
    }

    public void testExpiredDeadlinePassesThrough() throws Throwable {
        runTestOnUiThread(() -> {
            var pending = pending(0);
            Window window = new Window();
            assertFalse(pending.defer(window));
            pending.resume();
            assertEquals(0, window.calls);
        });
    }
}
