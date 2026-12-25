// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.atomic.AtomicInteger;

/** Count complete outgoing WebSocket frames without connecting to Chrome. */
public final class RecordingCdp {
    public final AtomicInteger writes = new AtomicInteger();
    public final CdpClient client = new CdpClient(new DevToolsWire(null, new ByteArrayOutputStream() {
        @Override public void flush() { writes.incrementAndGet(); }
    }));
}
