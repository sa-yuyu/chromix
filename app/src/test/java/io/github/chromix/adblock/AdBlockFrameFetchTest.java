// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockFrameFetchTest {
    @Test public void onlyWorkerTargetsActivateSubresourceInterception() throws Exception {
        var ids = AdBlockFrameFetch.workerIds(new JSONArray("""
                [{type:'page',targetId:'p'},{type:'shared_worker',targetId:''},
                 {type:'shared_worker',targetId:'w'},{type:'service_worker',targetId:'sw'}]
                """));
        assertEquals(Set.of("w"), ids);
        assertEquals(List.of("Other"), types(false, false));
        assertTrue(types(false, true).containsAll(List.of("Other", "XHR", "Script")));
        assertEquals(types(true, false), types(true, true));
        assertTrue(types(true, true).containsAll(List.of("Image", "Stylesheet", "XHR", "Script")));
    }

    private List<String> types(boolean fallback, boolean active) throws Exception {
        JSONArray patterns = AdBlockFrameFetch.patterns(fallback, active).getJSONArray("patterns");
        List<String> result = new ArrayList<>();
        for (int i = 0; i < patterns.length(); i++) result.add(patterns.getJSONObject(i).getString("resourceType"));
        return result;
    }

    @Test public void rejectedTimeoutRetriesOnlyLiveSessionsInSameProfile() {
        var owners = new LinkedHashMap<AdBlockSession, String>();
        for (int i = 0; i < 5; i++) {
            owners.put(new AdBlockSession(i, () -> null, () -> null, null, null, null, null),
                    i == 1 ? "private" : "normal");
        }
        var attempts = new ArrayList<Integer>();
        try {
            assertTrue(AdBlockFrameFetch.dispatch(owners, "normal", session -> {
                attempts.add(session.tabId);
                if (session.tabId == 0) session.loop.shutdown();
                session.loop.schedule(() -> {}, 1, TimeUnit.SECONDS).cancel(false);
                return true;
            }));
            assertEquals(List.of(0, 2), attempts);
            for (var owner : owners.keySet()) if (owner.tabId > 1) owner.closed = true;
            attempts.clear();
            assertFalse(AdBlockFrameFetch.dispatch(owners, "normal", session -> {
                attempts.add(session.tabId);
                session.loop.schedule(() -> {}, 1, TimeUnit.SECONDS);
                return true;
            }));
            assertEquals(List.of(0), attempts);
        } finally {
            for (var owner : owners.keySet()) owner.loop.shutdownNow();
        }
    }
}
