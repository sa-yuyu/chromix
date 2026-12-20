package io.github.chromix.script;

import java.util.BitSet;

/** Main thread only. Cancelled pickers retain their code until Android delivers the result. */
final class PickerCodes {
    private static final int FIRST = 0x7200, COUNT = 0x8000 - FIRST;
    private final BitSet reserved = new BitSet(COUNT), late = new BitSet(COUNT);
    private int next;

    int acquire() {
        int slot = reserved.nextClearBit(next);
        if (slot >= COUNT) slot = reserved.nextClearBit(0);
        if (slot >= COUNT) throw new IllegalStateException("保存操作过多，请稍后重试或重启 Chrome");
        reserved.set(slot);
        next = (slot + 1) % COUNT;
        return FIRST + slot;
    }

    void release(int code) {
        if (code < FIRST || code >= FIRST + COUNT) return;
        int slot = code - FIRST;
        late.clear(slot);
        reserved.clear(slot);
    }
    void awaitResult(int code) { late.set(code - FIRST); }
    boolean consumeLate(int code) {
        if (code < FIRST || code >= FIRST + COUNT || !late.get(code - FIRST)) return false;
        late.clear(code - FIRST);
        release(code);
        return true;
    }
}
