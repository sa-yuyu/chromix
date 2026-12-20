// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.io.IOException;

/** Counts each retained download once, including bytes in flight. */
final class SubscriptionBudget {
    private long remaining;
    SubscriptionBudget(long limit) { remaining = limit; }

    final class Reservation {
        private int bytes;
        private boolean released;
        synchronized void resize(int size) throws IOException {
            if (released) throw new IOException("订阅下载已取消");
            synchronized (SubscriptionBudget.this) {
                long extra = (long) size - bytes;
                if (extra > remaining) throw new IOException("广告订阅缓存超过容量限制");
                remaining -= extra;
                bytes = size;
            }
        }
        synchronized void release() {
            synchronized (SubscriptionBudget.this) {
                remaining += bytes;
                bytes = 0;
                released = true;
            }
        }
    }
}
