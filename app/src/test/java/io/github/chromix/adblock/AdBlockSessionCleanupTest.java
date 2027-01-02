// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.RecordingCdp;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockSessionCleanupTest {
    private static final class Fixture implements AutoCloseable {
        final RecordingCdp wire = new RecordingCdp();
        final AdBlockSession owner = new AdBlockSession(1, () -> null, () -> null, null, null, null, null);
        final AdBlockFiltering filtering = new AdBlockFiltering(owner);

        Fixture() {
            owner.cdp = wire.client;
            owner.browser = new AdBlockBrowser(false, browser -> { throw new AssertionError(); });
            owner.browser.owners.put(owner, "");
        }

        AdBlockSession.FrameTarget detachedRoot() throws Exception {
            var root = owner.new FrameTarget(wire.client, owner.rootFrames, null);
            // The recording socket cannot acknowledge script or style removal.
            root.gone = true;
            root.scripts.detached();
            root.styles.detached();
            return root;
        }

        void assertPageReleased() {
            assertTrue(owner.awaitClosed(TimeUnit.SECONDS.toNanos(2)));
            assertFalse(owner.browser.owners.containsKey(owner));
            assertTrue(wire.client.isClosed());
        }

        @Override public void close() {
            owner.loop.shutdownNow();
            wire.client.close();
        }
    }

    @Test public void closingBeforeSetupIsIdempotentAndReleasesPage() {
        try (Fixture f = new Fixture()) {
            f.owner.ready = true;
            f.owner.close();
            f.owner.close();
            assertTrue(f.owner.closed);
            assertFalse(f.owner.ready);
            f.assertPageReleased();
            assertNull(f.owner.failure);
        }
    }

    @Test public void failedFramesStillWaitForRootBeforeReleasingConnections() throws Exception {
        try (Fixture f = new Fixture()) {
            var root = f.detachedRoot();
            root.preparing = new CompletableFuture<>();
            CompletableFuture<Void> frames = new CompletableFuture<>();
            f.owner.closed = true;
            AdBlockSessionCleanup.closePage(f.owner, f.filtering, root, () -> frames);
            f.owner.loop.submit(() -> {}).get(2, TimeUnit.SECONDS);
            assertTrue(root.stopping);
            frames.completeExceptionally(new IllegalStateException());
            assertTrue(f.owner.browser.owners.containsKey(f.owner));
            assertFalse(f.wire.client.isClosed());
            assertFalse(f.owner.loop.isShutdown());
            root.preparing.complete(null);
            f.assertPageReleased();
            assertEquals("页面清理未全部确认，请刷新网页", f.owner.failure);
        }
    }

    @Test public void synchronousFailureStillClosesRootAndPreservesOriginalReason() throws Exception {
        try (Fixture f = new Fixture()) {
            var root = f.detachedRoot();
            f.owner.closed = true;
            f.owner.failure = "disconnected";
            AdBlockSessionCleanup.closePage(f.owner, f.filtering, root, () -> { throw new LinkageError(); });
            f.assertPageReleased();
            assertTrue(root.stopping);
            assertEquals("disconnected", f.owner.failure);
        }
    }

    @Test public void previewDetachesRootWithoutClosingSharedSocket() throws Exception {
        try (Fixture f = new Fixture()) {
            f.owner.rootTarget = f.owner.new FrameTarget(f.wire.client, f.owner.rootFrames, null);
            f.owner.closed = true;
            AdBlockSessionCleanup.closePreview(f.owner, f.filtering);
            assertTrue(f.owner.awaitClosed(TimeUnit.SECONDS.toNanos(2)));
            assertTrue(f.owner.rootTarget.gone);
            assertFalse(f.wire.client.isClosed());
            assertEquals(0, f.wire.writes.get());
        }
    }

    @Test public void failedPreviewClosesSharedSocketImmediately() {
        try (Fixture f = new Fixture()) {
            f.owner.closed = true;
            f.owner.failure = "disconnected";
            AdBlockSessionCleanup.closePreview(f.owner, f.filtering);
            assertTrue(f.wire.client.isClosed());
            assertTrue(f.owner.awaitClosed(TimeUnit.SECONDS.toNanos(2)));
        }
    }
}
