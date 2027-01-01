// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.function.Consumer;

final class HostScanTiming {
    void mark(String name) {}
    Consumer<String> dexSteps() { return null; }
    void finish() {}
}
