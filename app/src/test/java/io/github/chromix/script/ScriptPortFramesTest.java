// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static io.github.chromix.script.ScriptPortFrames.*;
import static org.junit.Assert.*;

public final class ScriptPortFramesTest {
    private static byte[] header(int id, int seq, int value) {
        return ByteBuffer.allocate(12).putInt(id).putInt(seq).putInt(value).array();
    }

    private static Packet send(ScriptPortFrames frames, int id, int seq, int count) {
        Packet p = new Packet(id, seq, 0, null, count, () -> true);
        assertTrue(frames.add(p));
        p.sent = true;
        return p;
    }

    @Test public void concurrentReadsCanCompleteInReverseOrderWithoutCopying() {
        ScriptPortFrames frames = new ScriptPortFrames();
        Packet first = send(frames, 1, 3, MAX_PULL);
        Packet other = send(frames, 2, 1, 1);
        byte[] tail = {42}, full = new byte[MAX_PULL];
        assertTrue(frames.receive(header(2, 1, -1)));
        assertTrue(frames.receive(tail));
        assertSame(tail, other.answer.poll());
        assertNull(first.answer.poll());
        assertTrue(frames.receive(header(1, 3, -MAX_PULL)));
        assertTrue(frames.receive(full));
        assertSame(full, first.answer.poll());
        assertEquals(0, frames.waiting().length);
    }

    @Test public void cancelledBodyCannotAcknowledgeSiblingOrReachReplacement() {
        ScriptPortFrames frames = new ScriptPortFrames();
        Packet cancelled = send(frames, 1, 1, 12);
        Packet push = new Packet(2, 4, 24, new byte[]{11,12,13}, 2, () -> true);
        assertTrue(frames.add(push));
        push.sent = true;
        assertArrayEquals(new byte[]{11,12}, java.util.Arrays.copyOfRange(push.frame, HEADER_BYTES, push.frame.length));
        assertTrue(frames.receive(header(1,1,-12)));
        frames.remove(cancelled);
        Packet replacement = send(frames,1,2,12);
        assertTrue(frames.receive(header(2,4,26)));
        assertNull(push.answer.poll());
        assertNull(replacement.answer.poll());
        assertTrue(frames.receive(header(99,1,-12)));
        assertTrue(frames.receive(header(2,4,26)));
        assertNull(push.answer.poll());
        assertTrue(frames.receive(header(2,4,26)));
        assertSame(ACK, push.answer.poll());
    }

    @Test public void rejectInvalidRepliesWithoutDeliveringAnyBytes() {
        for (byte[] bad : new byte[][] {null, new byte[8], header(1,1,0), header(1,1,4),
                header(1,2,-4), header(1,1,-3), header(1,1,Integer.MIN_VALUE), header(1,1,-MAX_PULL-1)}) {
            ScriptPortFrames frames = new ScriptPortFrames();
            Packet p = send(frames,1,1,4);
            assertFalse(frames.receive(bad));
            assertTrue(p.answer.isEmpty());
            frames.close();
            assertSame(FAILED, p.answer.poll());
        }
        ScriptPortFrames frames = new ScriptPortFrames();
        send(frames,1,1,4);
        assertTrue(frames.receive(header(1,1,-4)));
        assertFalse(frames.receive(new byte[3]));
    }

    @Test public void recheckAuthorityOnBodyArrivalAndWakeAllOnClose() {
        ScriptPortFrames frames = new ScriptPortFrames();
        AtomicBoolean active = new AtomicBoolean(true);
        Packet revoked = new Packet(1,1,0,null,4,active::get);
        assertTrue(frames.add(revoked));
        revoked.sent = true;
        assertTrue(frames.receive(header(1,1,-4)));
        active.set(false);
        assertTrue(frames.receive(new byte[4]));
        assertSame(FAILED, revoked.answer.poll());
        Packet sent = send(frames,2,1,8);
        Packet waiting = new Packet(3,1,0,null,5,active::get);
        assertTrue(frames.add(waiting));
        assertFalse(frames.add(waiting));
        frames.close();
        frames.close();
        assertSame(FAILED, sent.answer.poll());
        assertSame(FALLBACK, waiting.answer.poll());
    }

    @Test public void limitOutstandingOperationsAndValidateRequestRanges() {
        ScriptPortFrames frames = new ScriptPortFrames();
        for (int i=1; i<=8; ++i) send(frames,i,1,1);
        assertFalse(frames.add(new Packet(9,1,0,null,1,()->true)));
        assertThrows(IllegalArgumentException.class, () -> new Packet(1,1,0,null,MAX_PULL+1,()->true));
        int oversized = ScriptResponseStream.CHUNK_BYTES + 1;
        assertThrows(IllegalArgumentException.class, () -> new Packet(1,1,0,new byte[oversized],oversized,()->true));
        assertThrows(IllegalArgumentException.class, () -> new Packet(1,1,(1L << 53) - 1,null,1,()->true));
        assertThrows(IllegalArgumentException.class, () -> new Packet(1,1,Long.MAX_VALUE,null,1,()->true));
        assertThrows(IllegalArgumentException.class, () -> new Packet(1,1,1L << 32,new byte[1],1,()->true));
    }
}
