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

    @Test public void downloadLimitIsEnforcedBeforeLocalTransferAllocation() {
        long limit = 256L * 1024 * 1024;
        assertEquals(limit, ScriptDownload.MAX_BYTES);
        ScriptDownload.checkSize(0);
        ScriptDownload.checkSize(limit - 1);
        ScriptDownload.checkSize(limit);
        assertThrows(IllegalArgumentException.class, () -> ScriptDownload.checkSize(-1));
        assertThrows(IllegalArgumentException.class, () -> ScriptDownload.checkSize(limit + 1));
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
                reply.accept(encode(Arrays.copyOfRange(bytes, offset, offset + count)));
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
