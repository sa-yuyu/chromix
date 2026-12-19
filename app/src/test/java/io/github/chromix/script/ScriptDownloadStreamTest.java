package io.github.chromix.script;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptDownloadStreamTest {
    private static String encode(byte[] bytes) { return Base64.getEncoder().encodeToString(bytes); }

    @Test public void localSizesMustBeExactJavascriptIntegers() {
        ScriptDownload.checkSize(0);
        ScriptDownload.checkSize(256L * 1024 * 1024 + 1);
        ScriptDownload.checkSize((1L << 53) - 1);
        assertThrows(IllegalArgumentException.class, () -> ScriptDownload.checkSize(-1));
        assertThrows(IllegalArgumentException.class, () -> ScriptDownload.checkSize(1L << 53));
    }

    @Test public void fourMiBReadsCrossTwoAndFourGiBAndFinishWithOneByte() throws Exception {
        // Reuse a single block and count bytes without allocating a multi-GiB file.
        long size = (1L << 32) + 1;
        byte[] block = new byte[4 * 1024 * 1024];
        class Counter extends java.io.OutputStream {
            long written;
            int acknowledgements;
            @Override public void write(int b) { fail(); }
            @Override public void write(byte[] bytes, int start, int count) { written += count; }
        }
        Counter out = new Counter();
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        cancel.binary = new ScriptPortTransfer(1, () -> true, new ScriptPortTransfer.Dispatcher() {
            @Override public boolean submit(ScriptPortFrames.Packet packet) {
                var header = java.nio.ByteBuffer.wrap(packet.frame);
                assertEquals(out.written, header.getLong(8));
                int count = (int) Math.min(block.length, size - out.written);
                assertEquals(-count, header.getInt(16));
                packet.answer.add(count == block.length ? block : new byte[count]);
                return true;
            }
            @Override public void acknowledged(boolean pull) {
                assertTrue(pull);
                out.acknowledgements++;
            }
            @Override public void discard(ScriptPortFrames.Packet packet, boolean timedOut) { fail(); }
        }, cancel);
        ScriptDownloadStream.transferTo((offset, count, reply) -> fail(), size, out, cancel, (n, total) -> {
            assertEquals(size, total);
            assertEquals(out.written, n);
        });
        assertEquals(size, out.written);
        assertEquals(1, out.acknowledgements);
    }

    @Test public void rejectedPortReadsTheFullFileInBoundedCdpRanges() throws Exception {
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        int limit = 384 * 1024;
        int size = 4 * 1024 * 1024 + 17;
        ArrayList<Long> offsets = new ArrayList<>();
        cancel.binary = new ScriptPortTransfer(1, () -> true, new ScriptPortTransfer.Dispatcher() {
            @Override public boolean submit(ScriptPortFrames.Packet packet) {
                assertTrue(offsets.isEmpty());
                assertEquals(-4 * 1024 * 1024, packet.expected);
                packet.fail();
                return true;
            }
            @Override public void acknowledged(boolean pull) { fail(); }
            @Override public void discard(ScriptPortFrames.Packet packet, boolean timedOut) { fail(); }
        }, cancel);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ScriptDownloadStream.transferTo((offset, count, reply) -> {
            offsets.add(offset);
            assertEquals(out.size(), offset);
            assertEquals(Math.min(limit, size - offset), count);
            reply.accept(encode(new byte[count]));
        }, size, out, cancel, (n, total) -> {});
        assertEquals(11, offsets.size());
        assertEquals(size, out.size());
    }

    @Test public void firstAndFinalProgressAreImmediateAndIntermediateEventsAreSpaced() throws Exception {
        int limit = ScriptUpload.CHUNK_BYTES;
        long size = 5L * limit;
        long[] millis = {0, 249, 250, 499, 500};
        ArrayList<Long> progress = new ArrayList<>();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String block = encode(new byte[limit]);
        ScriptDownloadStream.transferTo((offset, count, reply) -> reply.accept(block), size, out,
                new ScriptNetwork.Cancellation(), (n, total) -> {
                    assertEquals(out.size(), n);
                    assertEquals(size, total);
                    progress.add(n);
                }, () -> java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(millis[out.size() / limit - 1]));
        assertEquals(java.util.List.of((long) limit, 3L * limit, size), progress);
    }

    @Test public void localChunkEdgesHaveOneFinalProgressAndExactContent() throws Exception {
        int limit = ScriptUpload.CHUNK_BYTES;
        for (int size : new int[] {0, limit - 1, limit, limit + 1, limit * 2 + 1}) {
            byte[] bytes = new byte[size];
            new java.util.Random(42).nextBytes(bytes);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ArrayList<Long> progress = new ArrayList<>();
            ScriptDownloadStream.transferTo((offset, count, reply) -> {
                assertEquals(out.size(), offset);
                assertTrue(count > 0 && count <= limit && offset + count <= size);
                int start = Math.toIntExact(offset);
                reply.accept(encode(Arrays.copyOfRange(bytes, start, start + count)));
            }, size, out, new ScriptNetwork.Cancellation(), (n, total) -> {
                assertEquals(size, total);
                assertEquals(n, out.size());
                if (!progress.isEmpty()) assertTrue(n > progress.get(progress.size() - 1));
                progress.add(n);
            });
            assertArrayEquals(bytes, out.toByteArray());
            assertEquals(Long.valueOf(size), progress.get(progress.size() - 1));
        }
    }

    @Test public void failedOutputNeverReportsFinalProgressOrRequestsMoreBytes() {
        for (boolean flush : new boolean[] {false, true}) {
            java.io.OutputStream full = new java.io.OutputStream() {
                @Override public void write(int value) throws IOException {
                    if (!flush) throw new IOException("fixture full");
                }
                @Override public void flush() throws IOException { throw new IOException("flush failed"); }
            };
            assertThrows(IOException.class, () -> ScriptDownloadStream.transferTo((offset, count, reply) -> {
                assertEquals(0, offset);
                reply.accept(encode(new byte[count]));
            }, flush ? 1 : ScriptUpload.CHUNK_BYTES + 1, full, new ScriptNetwork.Cancellation(), (n, total) -> fail()));
        }
    }

    @Test public void invalidOrCancelledRangeIsNeverWritten() {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (String encoded : new String[] {null, "", "!!!!", "AQ==", "AQIDBA=="}) {
            assertThrows(IOException.class, () -> ScriptDownloadStream.transferTo(
                    (offset, count, reply) -> reply.accept(encoded), 3, output,
                    new ScriptNetwork.Cancellation(), (n, total) -> fail()));
        }
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        assertThrows(IOException.class, () -> ScriptDownloadStream.transferTo((offset, count, reply) -> {
            cancel.abort();
            reply.accept("AQID");
        }, 3, output, cancel, (n, total) -> fail()));
        assertEquals(0, output.size());
    }

    @Test public void deadlineAppliesWhileReadingAndBetweenRanges() {
        ScriptNetwork.Cancellation timeout = new ScriptNetwork.Cancellation();
        timeout.deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(50);
        assertThrows(SocketTimeoutException.class, () -> ScriptDownloadStream.transferTo(
                (offset, count, reply) -> {}, 1, new ByteArrayOutputStream(), timeout, (n, total) -> fail()));
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThrows(SocketTimeoutException.class, () -> ScriptDownloadStream.transferTo((offset, count, reply) -> {
            assertEquals(0, offset);
            reply.accept(encode(new byte[count]));
        }, ScriptUpload.CHUNK_BYTES + 1, out, cancel, (n, total) -> cancel.deadline = System.nanoTime()));
        assertEquals(ScriptUpload.CHUNK_BYTES, out.size());
    }
}
