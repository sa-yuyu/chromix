// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.host.NativeDevToolsBridge.ScriptSpec;
import java.util.List;

/** Release builds never request debugger waits for filtering. */
final class ScriptletFrameWait {
    static ScriptletFrameWait open(int tabId) { return null; }
    void update(List<ScriptSpec> specs) {}
    void close() {}
}
