// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import static io.github.chromix.script.ScriptPortFrames.*;

/** Per request. The network worker alone waits for acknowledgements and owns sequence numbers. */
final class ScriptPortTransfer {
    interface Dispatcher {
        boolean submit(Packet packet);
        void acknowledged(boolean pull);
        void discard(Packet packet, boolean timedOut);
    }
    private final int id;
    private final BooleanSupplier current;
    private final Dispatcher dispatcher;
    private final ScriptNetwork.Cancellation cancel;
    private int sequence, received;
    private boolean fallback, started;

    ScriptPortTransfer(int id, BooleanSupplier current, Dispatcher dispatcher, ScriptNetwork.Cancellation cancel) {
        this.id = id;
        this.current = current;
        this.dispatcher = dispatcher;
        this.cancel = cancel;
    }

    byte[] pull(long offset, int length, long deadline) throws IOException {
        return exchange(offset, null, length, deadline);
    }

    boolean push(byte[] bytes, int length, long deadline) throws IOException {
        if (exchange(received, bytes, length, deadline) == null) return false;
        received += length;
        return true;
    }

    private byte[] exchange(long offset, byte[] bytes, int count, long deadline) throws IOException {
        if (fallback) return null;
        cancel.check();
        long end = Math.min(deadline, System.nanoTime() + TimeUnit.SECONDS.toNanos(6));
        // One outstanding frame per request, so the positive serial can wrap.
        sequence = sequence == Integer.MAX_VALUE ? 1 : sequence + 1;
        Packet packet = new Packet(id, sequence, offset, bytes, count, current);
        if (!dispatcher.submit(packet)) throw new IOException("页面已关闭");
        boolean answered = false;
        try {
            for (;;) {
                cancel.check();
                long left = end - System.nanoTime();
                if (left <= 0) throw new SocketTimeoutException("传输数据分块超时");
                byte[] result = packet.answer.poll(Math.min(left, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                if (result == null) continue;
                answered = true;
                cancel.check();
                ScriptNetwork.remaining(deadline);
                // Replay only before the first frame was sent. Never repeat a request or mix response transports.
                if (result == FALLBACK && !started) { fallback = true; return null; }
                if (result == FAILED || result == FALLBACK) throw new IOException("数据通道已关闭");
                if (!started) dispatcher.acknowledged(bytes == null);
                started = true;
                return result;
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("请求已取消", stopped);
        } finally {
            if (!answered) {
                packet.expired = true;
                dispatcher.discard(packet, !cancel.cancelled && System.nanoTime() >= end);
            }
        }
    }
}
