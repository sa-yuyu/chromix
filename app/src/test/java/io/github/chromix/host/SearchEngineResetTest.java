// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SearchEngineResetTest {
    private static final class WebData implements SearchEngineReset.WebDataOps {
        Set<String> columns = Set.of("starter_pack_id", "created_by_policy", "prepopulate_id");
        boolean hasMeta = true;
        boolean failCommit;
        boolean failMeta;
        List<String> events = new ArrayList<>();
        Map<String, String> meta = new HashMap<>(Map.of(SearchEngineReset.META_BUILTIN_VERSION, "159",
                SearchEngineReset.META_BUILTIN_COUNTRY, "CN"));

        @Override public boolean hasTable(String name) { return name.equals("keywords") || hasMeta; }
        @Override public Set<String> tableColumns(String table) { return columns; }
        @Override public int deleteKeywords(String where) {
            assertEquals("prepopulate_id > 0 AND starter_pack_id = 0 AND created_by_policy = 0", where);
            events.add("delete");
            return 7;
        }
        @Override public void setMeta(String key, String value) {
            if (failMeta) throw new IllegalStateException("metadata write failed");
            meta.put(key, value);
        }
        @Override public void deleteMeta(String key) { meta.remove(key); }
        @Override public void runInTransaction(Runnable work) {
            events.add("begin");
            work.run();
            if (failCommit) throw new IllegalStateException("commit failed");
            events.add("commit");
        }
    }

    @Test public void acknowledgesLegacyRequestOnlyAfterSuccessfulCommit() {
        WebData db = new WebData();
        assertEquals(7, SearchEngineReset.apply("true", () -> SearchEngineReset.resetWebData(db), request -> {
            assertEquals("true", request);
            db.events.add("ack");
            return true;
        }));
        assertEquals(List.of("begin", "delete", "commit", "ack"), db.events);
        assertEquals(Map.of(SearchEngineReset.META_BUILTIN_VERSION, "0"), db.meta);
    }

    @Test public void skipsMissingFileAndRejectsUnknownSchemaWithoutAcknowledgement() {
        WebData db = new WebData();
        assertEquals(-1, SearchEngineReset.apply(null, () -> { throw new AssertionError(); }, key -> true));
        assertEquals(-1, SearchEngineReset.apply("true", () -> -1, key -> { throw new AssertionError(); }));
        db.hasMeta = false;
        assertEquals(-1, SearchEngineReset.resetWebData(db));
        db.hasMeta = true;
        for (String missing : List.copyOf(db.columns)) {
            Set<String> old = db.columns;
            db.columns = new java.util.HashSet<>(old);
            db.columns.remove(missing);
            assertEquals(-1, SearchEngineReset.resetWebData(db));
            db.columns = old;
        }
        assertTrue(db.events.isEmpty());
    }

    @Test public void failedWriteOrCommitLeavesRequestForNextStartup() {
        WebData db = new WebData();
        var request = new AtomicReference<>("first");
        db.failMeta = true;
        assertThrows(IllegalStateException.class, () -> SearchEngineReset.apply(request.get(),
                () -> SearchEngineReset.resetWebData(db), key -> request.compareAndSet(key, null)));
        assertEquals("first", request.get());
        db.failMeta = false;
        db.failCommit = true;
        assertThrows(IllegalStateException.class, () -> SearchEngineReset.apply(request.get(),
                () -> SearchEngineReset.resetWebData(db), key -> request.compareAndSet(key, null)));
        assertEquals("first", request.get());
        db.failCommit = false;
        assertEquals(7, SearchEngineReset.apply(request.get(),
                () -> SearchEngineReset.resetWebData(db), key -> request.compareAndSet(key, null)));
        assertNull(request.get());
    }

    @Test public void interruptedAcknowledgementRetriesAndPreservesNewerRequest() {
        var request = new AtomicReference<>("first");
        assertThrows(IllegalStateException.class, () -> SearchEngineReset.apply(request.get(), () -> 2,
                key -> { throw new IllegalStateException("ack failed"); }));
        assertEquals("first", request.get());
        assertEquals(-1, SearchEngineReset.apply(request.get(), () -> {
            request.set("newer");
            return 0;
        }, key -> request.compareAndSet(key, null)));
        assertEquals("newer", request.get());
        assertEquals(0, SearchEngineReset.apply(request.get(), () -> 0, key -> request.compareAndSet(key, null)));
        assertNull(request.get());
    }
}
