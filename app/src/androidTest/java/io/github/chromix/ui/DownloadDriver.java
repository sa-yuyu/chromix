// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.test.InstrumentationTestRunner;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.function.Function;

/** Drives one side of the host's pre-confirmation file and request checks. */
public final class DownloadDriver extends InstrumentationTestCase {
    private String file;

    // Only invoked explicitly by the host, outside automatic test discovery.
    public void drive() {
        var args = ((InstrumentationTestRunner) getInstrumentation()).getArguments();
        file = args.getString("file", "");
        String step = args.getString("step", "");
        if (!file.matches("attachment-(direct|redirect|cancel)-[0-9a-f]{16}\\.bin")) {
            throw new IllegalArgumentException();
        }
        if (step.equals("open")) {
            await(this::prompt);
        } else if (step.equals("decide")) {
            var root = await(this::prompt);
            if (file.startsWith("attachment-cancel-")) {
                click(find(root, "Cancel", "取消"));
            } else {
                if (!chromeSelected(root)) {
                    click(find(root, "Downloader · ", "下载器 · "));
                    await(page -> {
                        var chrome = find(page, "Chrome built-in downloader", "Chrome 内置下载器");
                        return chrome != null && chrome.performAction(AccessibilityNodeInfo.ACTION_CLICK) ? page : null;
                    });
                    root = await(page -> prompt(page) != null && chromeSelected(page) ? page : null);
                }
                click(find(root, "Download", "下载"));
            }
            await(page -> prompt(page) == null ? page : null);
        } else throw new IllegalArgumentException();
    }

    private static boolean chromeSelected(AccessibilityNodeInfo root) {
        return find(root, "Downloader · Chrome built-in downloader", "下载器 · Chrome 内置下载器") != null;
    }

    private AccessibilityNodeInfo prompt(AccessibilityNodeInfo root) {
        return find(root, file) != null && find(root, "Confirm download", "确认下载") != null ? root : null;
    }

    private AccessibilityNodeInfo await(Function<AccessibilityNodeInfo, AccessibilityNodeInfo> query) {
        long until = SystemClock.elapsedRealtime() + 10000;
        do {
            var root = getInstrumentation().getUiAutomation().getRootInActiveWindow();
            if (root != null && "com.android.chrome".contentEquals(root.getPackageName())) {
                var match = query.apply(root);
                if (match != null) return match;
            }
            SystemClock.sleep(150);
        } while (SystemClock.elapsedRealtime() < until);
        throw new IllegalStateException();
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo root, String... labels) {
        for (String label : labels) {
            for (var node : root.findAccessibilityNodeInfosByText(label)) {
                if (!node.isVisibleToUser()) continue;
                String description = String.valueOf(node.getContentDescription());
                if (label.equals(String.valueOf(node.getText())) || description.equals(label)
                        || description.startsWith(label + "，") || description.startsWith(label + " · ")
                        || label.endsWith(" · ") && description.startsWith(label)) return node;
            }
        }
        return null;
    }

    private static void click(AccessibilityNodeInfo node) {
        while (node != null && !node.isClickable()) node = node.getParent();
        if (node == null || !node.isEnabled() || !node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            throw new IllegalStateException();
        }
    }
}
