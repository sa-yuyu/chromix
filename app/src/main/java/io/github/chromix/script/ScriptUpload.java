// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Base64;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import okio.BufferedSink;

/** Replayable request body. Only the network worker waits for a renderer read. */
final class ScriptUpload {
    static final int CHUNK_BYTES = 384 * 1024;
    static final ScriptUpload EMPTY = of(new byte[0]);
    interface Reader {
        void read(long offset, int length, Consumer<String> reply);
    }
    private final int length;
    private final byte[] inline;
    private final Reader reader;

    static ScriptUpload of(byte[] bytes) {
        return bytes == null ? null : new ScriptUpload(bytes.length, bytes, null);
    }

    static ScriptUpload streamed(long size, Reader reader) {
        if (size <= 0 || size > ScriptBridgeWire.MAX_BODY_BYTES || reader == null)
            throw new IllegalArgumentException("无效的请求体大小");
        return new ScriptUpload((int) size, null, reader);
    }

    private ScriptUpload(int length, byte[] inline, Reader reader) {
        this.length = length;
        this.inline = inline;
        this.reader = reader;
    }

    int length() { return length; }

    static byte[] read(Reader reader, long offset, int count, ScriptNetwork.Cancellation cancel, long deadline)
            throws IOException {
        cancel.check();
        ScriptNetwork.remaining(deadline);
        if (cancel.binary != null) {
            byte[] bytes = cancel.binary.pull(offset, count, deadline);
            if (bytes != null) return bytes;
        }
        // A rejected first port pull retries the same offset through the smaller CDP bridge.
        count = Math.min(count, CHUNK_BYTES);
        ArrayBlockingQueue<String> replies = new ArrayBlockingQueue<>(1);
        reader.read(offset, count, value -> replies.offer(value == null ? "" : value));
        long end = Math.min(deadline, System.nanoTime() + TimeUnit.SECONDS.toNanos(6));
        try {
            for (;;) {
                cancel.check();
                long left = end - System.nanoTime();
                if (left <= 0) throw new SocketTimeoutException("读取数据分块超时");
                String value = replies.poll(Math.min(left, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                if (value == null) continue;
                if (value.length() != (count + 2) / 3 * 4) throw new IOException("数据分块长度错误");
                byte[] chunk = Base64.getDecoder().decode(value);
                if (chunk.length != count) throw new IOException("数据分块内容不完整");
                return chunk;
            }
        } catch (IllegalArgumentException bad) {
            throw new IOException("无效的数据分块", bad);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("请求已取消", stopped);
        }
    }

    // Every write starts at zero so redirects and authentication retries see the same bytes.
    void writeTo(BufferedSink sink, ScriptNetwork.Cancellation cancel, long deadline,
                 ScriptNetwork.Observer observer) throws IOException {
        if (observer != null) observer.upload(0, length);
        long lastProgress = System.nanoTime();
        for (int offset = 0; offset < length;) {
            cancel.check();
            ScriptNetwork.remaining(deadline);
            int count = Math.min(CHUNK_BYTES, length - offset);
            byte[] bytes = inline == null ? read(reader, offset, count, cancel, deadline) : inline;
            int start = inline == null ? 0 : offset;
            for (int at = start; at < start + count;) {
                cancel.check();
                ScriptNetwork.remaining(deadline);
                int size = Math.min(8192, start + count - at);
                sink.write(bytes, at, size);
                offset += size;
                at += size;
                if (observer != null && offset < length
                        && System.nanoTime() - lastProgress >= TimeUnit.MILLISECONDS.toNanos(250)) {
                    observer.upload(offset, length);
                    lastProgress = System.nanoTime();
                }
            }
        }
        sink.flush();
        if (observer != null && length > 0) observer.upload(length, length);
    }
}
