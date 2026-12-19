package io.github.chromix.script;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptResponseStreamTest {
    @Test public void onlyBufferedBytesAndCompletionWakeConsumer() throws Exception {
        ScriptResponseStream stream = new ScriptResponseStream(new ScriptNetwork.Cancellation(), 0);
        assertFalse(stream.ready());
        byte[] expected = new byte[]{1, 2, 3};
        stream.write(expected);
        assertFalse(stream.ready()); // The producer has not flushed a deliverable chunk.
        stream.flush();
        assertTrue(stream.ready());
        assertArrayEquals(expected, stream.poll());
        assertFalse(stream.ready()); // Waiting for more network bytes is not useful work.
        stream.complete(new ScriptNetwork.Response());
        assertTrue(stream.ready());
    }

    @Test public void finalPartialChunkAndFailureAreDeliverable() throws Exception {
        ScriptResponseStream stream = new ScriptResponseStream(new ScriptNetwork.Cancellation(), 0);
        stream.write(new byte[]{7});
        stream.complete(new ScriptNetwork.Response());
        assertTrue(stream.ready());
        assertArrayEquals(new byte[]{7}, stream.poll());
        assertTrue(stream.ready());
        ScriptResponseStream failed = new ScriptResponseStream(new ScriptNetwork.Cancellation(), 0);
        failed.fail(new IOException("network failed"));
        assertTrue(failed.ready()); // XHR failure can be delivered without a body chunk.
    }

    @Test public void largeResponseRetainsOrderWithSlowConsumer() throws Exception {
        byte[] expected = new byte[1024 * 1024 + 3];
        for (int i = 0; i < expected.length; i++) expected[i] = (byte) (i * 31 + 7);
        ScriptNetwork.Response response = new ScriptNetwork.Response(); response.loaded = expected.length;
        ScriptResponseStream stream = new ScriptResponseStream(new ScriptNetwork.Cancellation(), 5000);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<?> producer = worker.submit(() -> {
                try { stream.write(expected); stream.complete(response); }
                catch (Exception failure) { stream.fail(failure); }
            });
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (System.nanoTime() < deadline) {
                boolean done = stream.done;
                byte[] chunk = stream.poll();
                if (chunk != null) { assertTrue(chunk.length <= ScriptResponseStream.CHUNK_BYTES); output.write(chunk); }
                else if (done) break;
                else Thread.sleep(1);
            }
            producer.get(1, TimeUnit.SECONDS);
            assertTrue(stream.done); assertNull(stream.failure);
            assertSame(response, stream.result); assertArrayEquals(expected, output.toByteArray());
        } finally { worker.shutdownNow(); worker.awaitTermination(2, TimeUnit.SECONDS); }
    }

    @Test public void blockedProducerIsCancelledAndFailureDiscardsQueuedBytes() throws Exception {
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        ScriptResponseStream stream = new ScriptResponseStream(cancel, 0);
        byte[] chunk = new byte[ScriptResponseStream.CHUNK_BYTES];
        stream.write(chunk); stream.write(chunk);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<?> producer = worker.submit(() -> assertThrows(IOException.class, () -> stream.write(chunk)));
            assertThrows(TimeoutException.class, () -> producer.get(30, TimeUnit.MILLISECONDS));
            cancel.abort(); producer.get(1, TimeUnit.SECONDS);
            IOException failure = new IOException("cancelled"); stream.fail(failure);
            assertTrue(stream.done); assertSame(failure, stream.failure); assertNull(stream.poll());
        } finally { worker.shutdownNow(); worker.awaitTermination(2, TimeUnit.SECONDS); }
    }

    @Test public void explicitTimeoutAndEmptyResponse() throws Exception {
        ScriptResponseStream timed = new ScriptResponseStream(new ScriptNetwork.Cancellation(), 1);
        Thread.sleep(5);
        assertThrows(SocketTimeoutException.class, () -> timed.write(1));
        ScriptResponseStream empty = new ScriptResponseStream(new ScriptNetwork.Cancellation(), 0);
        empty.complete(new ScriptNetwork.Response());
        assertTrue(empty.done); assertNull(empty.poll()); assertNotNull(empty.result);
    }
}
