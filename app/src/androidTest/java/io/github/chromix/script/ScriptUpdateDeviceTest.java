package io.github.chromix.script;

import android.test.AndroidTestCase;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class ScriptUpdateDeviceTest extends AndroidTestCase {
    private static final String SOURCE = "// ==UserScript==\n// @name example\n// @version 1\n"
            + "// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
    private static final String NEXT = SOURCE.replace("@version 1", "@version 2");

    private static void reply(LinkedBlockingQueue<Runnable> replies) throws Exception {
        Runnable callback = replies.poll(5, TimeUnit.SECONDS);
        assertNotNull("missing update callback", callback);
        callback.run();
    }

    public void testBatchDeleteBeforeSuccessThenUndo() throws Exception {
        var network = Executors.newSingleThreadExecutor();
        var replies = new LinkedBlockingQueue<Runnable>();
        try (var store = new ScriptStore(getContext(), null)) {
            String id = store.installOnline(null, SOURCE, "https://example.test/script.user.js");
            var updates = new ScriptUpdateController(store, new ScriptRemote(url -> NEXT),
                    network, null, replies::add, () -> {});
            updates.checkUpdates();
            reply(replies);
            assertEquals(1, updates.availableCount());
            updates.installAllUpdates();
            assertTrue(updates.isBatchRunning());
            network.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals("2", store.find(id).script.version);
            try (var deleted = store.deleteForUndo(id)) {
                reply(replies);
                assertFalse(updates.isBatchRunning());
                updates.forgetUpdate(id);
                deleted.restore();
            }
            assertNull(updates.installFor(store.find(id)));
            assertEquals("2", store.find(id).script.version);
        } finally { network.shutdownNow(); }
    }

    public void testStaleSuccessDoesNotDescribeLaterEdit() throws Exception {
        var network = Executors.newSingleThreadExecutor();
        var replies = new LinkedBlockingQueue<Runnable>();
        try (var store = new ScriptStore(getContext(), null)) {
            String id = store.installOnline(null, SOURCE, "https://example.test/script.user.js");
            var updates = new ScriptUpdateController(store, new ScriptRemote(url -> NEXT),
                    network, null, replies::add, () -> {});
            updates.installUpdate(store.find(id), null);
            network.submit(() -> {}).get(5, TimeUnit.SECONDS);
            store.save(id, NEXT + "\n// local", true);
            reply(replies);
            assertNull(updates.installFor(store.find(id)));
            updates.installUpdate(store.find(id), null);
            reply(replies);
            assertFalse(updates.installFor(store.find(id)).busy);
            assertEquals(NEXT, store.find(id).script.source);
        } finally { network.shutdownNow(); }
    }
}
