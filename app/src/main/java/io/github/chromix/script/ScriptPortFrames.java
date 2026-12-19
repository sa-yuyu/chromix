// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.BooleanSupplier;

/** One outstanding frame per operation. Only the UI thread modifies the router. */
final class ScriptPortFrames {
    static final int MAX_PULL = 4 * 1024 * 1024;
    static final int HEADER_BYTES = 20;
    private static final int MAX_RESPONSE = 64 * 1024 * 1024;
    static final byte[] FAILED = new byte[0];
    static final byte[] FALLBACK = new byte[0];
    static final byte[] ACK = new byte[0];

    static final class Packet {
        final int id, serial, expected;
        final BooleanSupplier current;
        final ArrayBlockingQueue<byte[]> answer = new ArrayBlockingQueue<>(1);
        byte[] frame;
        boolean sent;
        volatile boolean expired;

        Packet(int id, int serial, long offset, byte[] body, int count, BooleanSupplier current) {
            if (id <= 0 || serial <= 0 || count <= 0 || count > (body == null ? MAX_PULL : ScriptResponseStream.CHUNK_BYTES) || offset < 0
                    || offset > (body == null ? (1L << 53) - 1 : MAX_RESPONSE) - count)
                throw new IllegalArgumentException();
            this.id = id;
            this.serial = serial;
            this.current = current;
            // Negative lengths request a read. Positive lengths include a response body.
            expected = body == null ? -count : (int) offset + count;
            ByteBuffer out = ByteBuffer.allocate(HEADER_BYTES + (body == null ? 0 : count))
                    .putInt(id).putInt(serial).putLong(offset).putInt(body == null ? -count : count);
            if (body != null) out.put(body, 0, count);
            frame = out.array();
        }

        boolean live() { return !expired && current.getAsBoolean(); }
        void fail() { answer.offer(sent ? FAILED : FALLBACK); }
    }

    private final Map<Integer, Packet> pending = new HashMap<>();
    private int remaining;
    private Packet body;

    boolean add(Packet p) {
        if (pending.size() >= 8 || pending.containsKey(p.id)) return false;
        pending.put(p.id, p);
        return true;
    }

    Packet[] waiting() { return pending.values().toArray(new Packet[0]); }
    boolean contains(Packet p) { return pending.get(p.id) == p; }
    boolean awaitingBody() { return remaining != 0; }
    void remove(Packet p) {
        if (body == p) body = null; // still drain its body before parsing another header
        pending.remove(p.id, p);
    }

    boolean receive(byte[] data) {
        if (data == null) return false;
        if (remaining != 0) {
            if (data.length != remaining) return false;
            Packet target = body;
            remaining = 0;
            body = null;
            if (target != null) finish(target, data);
            return true;
        }
        if (data.length != 12) return false;
        ByteBuffer header = ByteBuffer.wrap(data);
        int id = header.getInt(), serial = header.getInt(), value = header.getInt();
        if (id <= 0 || serial <= 0 || value == 0 || value < -MAX_PULL || value > MAX_RESPONSE) return false;
        Packet p = pending.get(id);
        if (p != null && (!p.sent || p.serial != serial || p.expected != value)) return false;
        if (value < 0) {
            remaining = -value;
            body = p;
        } else if (p != null) finish(p, ACK);
        return true;
    }

    private void finish(Packet p, byte[] result) {
        remove(p);
        p.answer.offer(p.live() ? result : FAILED);
    }

    void close() {
        remaining = 0;
        body = null;
        for (Packet p : pending.values()) p.fail();
        pending.clear();
    }
}
