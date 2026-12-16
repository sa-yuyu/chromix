package io.github.chromix.host;

import io.github.chromix.R;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Executable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public final class NtpShortcutsPolicyTest {
    private record Tile(int origin) {}
    private static final class Bridge implements XposedInterface.Chain {
        List<?> incoming, received;
        int calls;
        boolean triggered, destroyed;
        Runnable onReplay;

        void update(boolean user, List<?> tiles) {
            if (destroyed) throw new IllegalStateException("destroyed");
            calls++;
            triggered = user;
            received = tiles;
            if (user && onReplay != null) onReplay.run();
        }

        @Override public Executable getExecutable() { throw new UnsupportedOperationException(); }
        @Override public Object getThisObject() { return this; }
        @Override public List<Object> getArgs() { return Arrays.asList(false, incoming); }
        @Override public Object getArg(int i) { return getArgs().get(i); }
        @Override public Object proceed() { return proceed(getArgs().toArray()); }
        @Override public Object proceed(Object[] args) {
            update((Boolean) args[0], (List<?>) args[1]);
            return null;
        }
        @Override public Object proceedWith(Object owner) { throw new UnsupportedOperationException(); }
        @Override public Object proceedWith(Object owner, Object[] args) { throw new UnsupportedOperationException(); }
    }

    private final HookRegistrationTest.Framework framework = new HookRegistrationTest.Framework();
    private final Bridge page = new Bridge();

    @Before public void start() {
        HookInstaller.initialize(framework.api);
        NtpShortcutsPolicy.disable();
    }

    @After public void stop() {
        NtpShortcutsPolicy.disable();
        HookStatusFixture.resetHooks();
    }

    private void enable() throws Exception {
        var source = Tile.class.getDeclaredField("origin");
        source.setAccessible(true);
        NtpShortcutsPolicy.enable(Bridge.class.getDeclaredMethod("update", boolean.class, List.class), source);
    }

    private HookStatus.Entry status() { return HookStatus.entry("manual_ntp_shortcuts_only"); }

    @Test public void filtersOncePreservesOrderAndRestoresSnapshotAfterUnhook() throws Throwable {
        assertEquals(HookStatus.Health.OFF, status().health);
        assertEquals(R.string.manual_ntp_shortcuts_only, status().titleResource);
        assertEquals(0, framework.attempts);
        enable();
        enable();
        HookStatus.check();
        assertEquals(HookStatus.Health.PENDING, status().health);
        assertEquals(1, framework.attempts);
        var first = new Tile(3);
        var second = new Tile(3);
        var mixed = List.of(new Tile(0), first, new Tile(1), new Tile(2), second, new Tile(5), new Tile(6));
        var mutable = new ArrayList<>(mixed);
        page.incoming = mutable;
        framework.callbacks.get(0).intercept(page);
        assertEquals(HookStatus.Health.OK, status().health);
        assertFalse(page.triggered);
        assertEquals(mixed, mutable);
        assertEquals(2, page.received.size());
        assertSame(first, page.received.get(0));
        assertSame(second, page.received.get(1));
        mutable.clear();
        page.onReplay = () -> {
            assertEquals(1, framework.removed);
            NtpShortcutsPolicy.disable();
        };
        NtpShortcutsPolicy.disable();
        assertEquals(HookStatus.Health.OFF, status().health);
        assertEquals("", status().error);
        assertEquals(2, page.calls);
        assertTrue(page.triggered);
        assertEquals(mixed, page.received);
        enable();
        page.incoming = mixed;
        framework.callbacks.get(0).intercept(page); // A stale callback must pass through.
        assertSame(mixed, page.received);
        NtpShortcutsPolicy.disable();
        assertEquals(3, page.calls);
        assertEquals(2, framework.removed);
    }

    @Test public void onlyLatestListPerPageIsReplayedEvenWhenEmptyOrDestroyed() throws Throwable {
        enable();
        var hook = framework.callbacks.get(0);
        var other = new Bridge();
        var closed = new Bridge();
        for (Bridge bridge : List.of(page, other, closed)) {
            bridge.incoming = List.of(new Tile(0));
            hook.intercept(bridge);
            assertTrue(bridge.received.isEmpty());
        }
        closed.destroyed = true;
        page.incoming = List.of();
        hook.intercept(page);
        assertSame(page.incoming, page.received);
        NtpShortcutsPolicy.disable();
        assertTrue(page.received.isEmpty());
        assertTrue(page.triggered);
        assertEquals(other.incoming, other.received);
        assertEquals(2, other.calls);
        assertEquals(1, closed.calls);
        assertTrue(status().error.contains("IllegalStateException"));
    }

    @Test public void nullUpdatePassesThroughWithoutErrorAndInvalidatesOnlyItsPage() throws Throwable {
        enable();
        HookStatus.check();
        var hook = framework.callbacks.get(0);
        var other = new Bridge();
        page.incoming = other.incoming = List.of(new Tile(0), new Tile(3));
        hook.intercept(page);
        hook.intercept(other);
        page.incoming = null;
        hook.intercept(page);
        assertNull(page.received);
        assertEquals(HookStatus.Health.OK, status().health);
        NtpShortcutsPolicy.disable();
        assertEquals(2, page.calls);
        assertEquals(2, other.calls);
        assertEquals(other.incoming, other.received);
    }

    @Test public void unexpectedItemRestoresOriginalArgumentsAndInvalidatesStaleSnapshot() throws Throwable {
        enable();
        var hook = framework.callbacks.get(0);
        page.incoming = List.of(new Tile(1));
        hook.intercept(page);
        page.incoming = List.of(new Tile(0), new Object(), new Tile(3));
        hook.intercept(page);
        assertSame(page.incoming, page.received);
        assertEquals(HookStatus.Health.ERROR, status().health);
        NtpShortcutsPolicy.disable();
        assertEquals(2, page.calls);
    }
}
