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

    public void testStaleBatchFailurePreservesNewScriptAndSettlesBatch() throws Exception {
        var network = Executors.newSingleThreadExecutor();
        var replies = new LinkedBlockingQueue<Runnable>();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        try (var store = new ScriptStore(getContext(), null)) {
            String id = store.installOnline(null, SOURCE, "https://example.test/script.user.js");
            var updates = new ScriptUpdateController(store, new ScriptRemote(url -> {
                if (calls.incrementAndGet() == 1) return NEXT;
                throw new java.io.IOException("offline");
            }), network, null, replies::add, () -> {});
            updates.checkUpdates();
            reply(replies);
            updates.installAllUpdates();
            network.submit(() -> {}).get(5, TimeUnit.SECONDS);
            var catalog = updates.catalog();
            assertEquals(1, catalog.available());
            assertEquals(1, catalog.visible(2, "", 0, java.util.Locale.ENGLISH).size());
            assertFalse(updates.canInstallUpdates());
            store.save(id, SOURCE + "\n// newer", false);
            reply(replies);
            assertFalse(updates.isBatchRunning());
            assertNull(updates.installFor(store.find(id)));
            assertEquals(0, updates.availableCount());
            assertFalse(store.find(id).enabled);
            assertEquals(SOURCE + "\n// newer", store.find(id).script.source);
        } finally { network.shutdownNow(); }
    }

    public void testEditorCommitRejectsReplacedOrDeletedScriptAndPreservesLatestToggle() throws Exception {
        String database = "edit-" + java.util.UUID.randomUUID() + ".db";
        String origin = "https://example.test/script.user.js";
        String id;
        try {
            try (var store = new ScriptStore(getContext(), database)) {
                id = store.installOnline(null, SOURCE, origin);
                var base = store.find(id);
                store.enable(id, false);
                store.saveEdited(base, SOURCE + "\n// local");
                assertFalse(store.find(id).enabled);
                assertEquals(origin, store.find(id).sourceUrl);
                var beforeUpdate = store.find(id);
                store.installOnline(beforeUpdate, NEXT, origin);
                try { store.saveEdited(beforeUpdate, SOURCE); fail("Stale editor replaced update"); }
                catch (ScriptStore.EditConflict expected) { }
            }
            try (var reopened = new ScriptStore(getContext(), database)) {
                var latest = reopened.find(id);
                assertEquals(NEXT, latest.script.source);
                assertFalse(latest.enabled);
                reopened.delete(id);
                try { reopened.saveEdited(latest, SOURCE); fail("Deleted script restored silently"); }
                catch (ScriptStore.EditConflict expected) { }
                assertTrue(reopened.all().isEmpty());
            }
        } finally { getContext().deleteDatabase(database); }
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
