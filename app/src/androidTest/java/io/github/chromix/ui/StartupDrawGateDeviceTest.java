// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

public final class StartupDrawGateDeviceTest extends InstrumentationTestCase {
    private long deadline;
    private final StartupDrawGate gate = new StartupDrawGate(new Handler(Looper.getMainLooper()), () -> deadline);

    private FrameLayout window(Locale locale, int style) {
        var base = getInstrumentation().getTargetContext();
        var config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(locale);
        config.fontScale = 1.6f;
        var root = new FrameLayout(new ContextThemeWrapper(base.createConfigurationContext(config), style));
        var content = new View(root.getContext());
        content.setId(android.R.id.content);
        root.addView(content);
        return root;
    }

    public void testCacheHitAndExpiredDeadlineSkipScreen() throws Throwable {
        runTestOnUiThread(() -> {
            var root = window(Locale.US, android.R.style.Theme_Material_Light);
            gate.watch(root);
            deadline = SystemClock.uptimeMillis();
            gate.watch(root);
            assertEquals(1, root.getChildCount());
            assertFalse(root.getViewTreeObserver().dispatchOnPreDraw());
        });
    }

    public void testWindowIsolationAndAccessibleStatus() throws Throwable {
        runTestOnUiThread(() -> {
            var first = window(Locale.SIMPLIFIED_CHINESE, android.R.style.Theme_Material);
            var second = window(Locale.US, android.R.style.Theme_Material_Light);
            deadline = SystemClock.uptimeMillis() + 5000;
            gate.watch(first);
            gate.watch(first);
            gate.watch(second);
            assertScreen(first, "chromix 正在准备…");
            assertScreen(second, "chromix is getting ready…");
            gate.release(first);
            assertEquals(1, first.getChildCount());
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, first.getChildAt(0).getImportantForAccessibility());
            assertEquals(2, second.getChildCount());
            gate.run();
            gate.run();
            assertEquals(1, second.getChildCount());
        });
    }

    private void assertScreen(FrameLayout root, String message) {
        assertEquals(2, root.getChildCount());
        assertFalse(root.getViewTreeObserver().dispatchOnPreDraw());
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                root.getChildAt(0).getImportantForAccessibility());
        var screen = (LinearLayout) root.getChildAt(1);
        assertTrue(screen.isClickable());
        assertFalse(gate.coveredFirstFrame(root.getViewTreeObserver()));
        int width = NativeUi.dp(root.getContext(), 320);
        int height = NativeUi.dp(root.getContext(), 480);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        var status = (TextView) screen.getChildAt(1);
        assertEquals(message, status.getText().toString());
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, status.getAccessibilityLiveRegion());
        assertTrue(status.getTop() > 0 && status.getBottom() < height);
    }

    public void testOnlyTheCoveredWindowCanDrawOneFrame() throws Throwable {
        runTestOnUiThread(() -> {
            var root = window(Locale.US, android.R.style.Theme_Material_Light);
            deadline = SystemClock.uptimeMillis() + 5000;
            gate.watch(root);
            var screen = (StartupDrawGate.Screen) root.getChildAt(1);
            assertFalse(screen.claimFirstFrame(root));
            assertScreen(root, "chromix is getting ready…");
            assertFalse(screen.claimFirstFrame(window(Locale.US, android.R.style.Theme_Material_Light)));
            screen.setAlpha(.5f);
            assertFalse(screen.claimFirstFrame(root));
            screen.setAlpha(1f);
            screen.setTranslationX(1);
            assertFalse(screen.claimFirstFrame(root));
            screen.setTranslationX(0);
            screen.setClipBounds(new android.graphics.Rect(0, 0, 1, 1));
            assertFalse(screen.claimFirstFrame(root));
            screen.setClipBounds(null);
            root.scrollTo(0, 1);
            assertFalse(screen.claimFirstFrame(root));
            root.scrollTo(0, 0);
            root.getChildAt(0).setZ(screen.getZ() + 1);
            assertFalse(screen.claimFirstFrame(root));
            root.getChildAt(0).setZ(0);
            var other = new View(root.getContext());
            root.addView(other);
            assertFalse(screen.claimFirstFrame(root));
            root.removeView(other);
            var statusBar = new View(root.getContext());
            statusBar.setId(android.R.id.statusBarBackground);
            var navBar = new View(root.getContext());
            navBar.setId(android.R.id.navigationBarBackground);
            root.addView(statusBar);
            root.addView(navBar);
            assertTrue(screen.claimFirstFrame(root));
            assertFalse(screen.claimFirstFrame(root));
            root.removeView(statusBar);
            root.removeView(navBar);
            gate.run();
        });
    }

    public void testTimeoutWithoutResolverCallback() throws Throwable {
        FrameLayout root = window(Locale.US, android.R.style.Theme_Material_Light);
        runTestOnUiThread(() -> {
            deadline = SystemClock.uptimeMillis() + 150;
            gate.watch(root);
            assertEquals(2, root.getChildCount());
        });
        SystemClock.sleep(200);
        runTestOnUiThread(() -> assertEquals(1, root.getChildCount()));
    }
}
