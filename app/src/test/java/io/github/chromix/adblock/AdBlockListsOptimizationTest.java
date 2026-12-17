// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import org.junit.Test;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public final class AdBlockListsOptimizationTest {
    @Test public void downloadSizeAccepts32MiBAndReportsLimitOnOverflow() throws Exception {
        int limit = 32 * 1024 * 1024;
        SubscriptionDownload.checkDownloadSize(-1); // Unknown Content-Length.
        SubscriptionDownload.checkDownloadSize(limit);
        IOException error = assertThrows(IOException.class, () -> SubscriptionDownload.checkDownloadSize(limit + 1));
        assertEquals("单个订阅超过 32 MiB", error.getMessage());
    }

    @Test public void detectsIncludeAndConditionDirectives() {
        assertTrue(AdBlockLists.mayContainDirectives("!#if env_mobile"));
        assertTrue(AdBlockLists.mayContainDirectives(" !#else"));
        assertTrue(AdBlockLists.mayContainDirectives("!#endif"));
        assertFalse(AdBlockLists.mayContainDirectives(null));
        assertFalse(AdBlockLists.mayContainDirectives(""));
        assertFalse(AdBlockLists.mayContainDirectives("||ads.example^\n! normal comment\nexample.org##.ad"));
        assertTrue(AdBlockLists.mayContainDirectives("! Title\n!#include child.txt\n||ads.example^"));
        assertTrue(AdBlockLists.mayContainDirectives("!#if env_chromium\n!#include filters-2025.txt\n!#endif"));
    }

}
