package io.github.chromix.script;

import org.junit.Test;
import static org.junit.Assert.*;

public final class PickerCodesTest {
    @Test public void reusesCompletedCodesButQuarantinesLateResults() {
        PickerCodes pool = new PickerCodes();
        int late = pool.acquire(), active = pool.acquire();
        pool.awaitResult(late);
        for (int i = 0; i < 10000; i++) {
            int code = pool.acquire();
            assertNotEquals(late, code);
            assertNotEquals(active, code);
            pool.release(code);
        }
        assertTrue(pool.consumeLate(late));
        assertFalse(pool.consumeLate(late));
        assertFalse(pool.consumeLate(active));
    }
}
