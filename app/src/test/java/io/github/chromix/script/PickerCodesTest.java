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

    @Test public void releaseImmediatelyFreesQuarantinedCode() {
        PickerCodes pool = new PickerCodes();
        int code = pool.acquire();
        pool.awaitResult(code);
        pool.release(code);
        assertFalse(pool.consumeLate(code));
        boolean reacquired = false;
        for (int i = 0; i < 4096; i++) {
            int next = pool.acquire();
            if (next == code) { reacquired = true; pool.release(next); break; }
            pool.release(next);
        }
        assertTrue(reacquired);
        pool.release(-1);
        pool.release(0x9000);
    }
}
