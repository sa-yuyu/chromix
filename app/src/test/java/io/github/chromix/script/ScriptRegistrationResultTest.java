// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import static org.junit.Assert.*;

import io.github.chromix.core.CdpErrors;
import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import io.github.chromix.script.ScriptEarlyRuntime.Target;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import org.junit.Test;

public final class ScriptRegistrationResultTest {
    private final Target root = new Target("", null);
    private final Target child = new Target("child", "");
    private final List<Target> evicted = new ArrayList<>();
    private final ScriptRegistrationResult result = new ScriptRegistrationResult(evicted::add);

    private static Prepared script(String world, String realm) {
        String source = "// ==UserScript==\n// @name Test\n// @match <all_urls>\n// @inject-into "
                + world + "\n// ==/UserScript==\nvoid 0;";
        return new Prepared(new ScriptStore.Entry("one", source, true), realm);
    }

    @Test public void emptyAndContentOnlyBatchesNeedNoFlush() {
        result.batchAdded(root, List.of());
        assertTrue(result.flushTargets().isEmpty());
        var content = script("content", "content");
        result.registered(child, content);
        result.batchAdded(root, List.of(content));
        assertTrue(result.flushTargets().isEmpty());
        assertNull(result.failure());
    }

    @Test public void flushOncePerTargetInFirstRequestOrderAcrossRegistrationSteps() {
        var page = script("page", "page");
        var replacement = new Target("child", "");
        result.registered(child, page);
        result.batchAdded(root, List.of(page));
        result.requireFlush(child);
        result.registered(root, page);
        result.requireFlush(replacement);
        assertEquals(List.of(child, root, replacement), List.copyOf(result.flushTargets()));
        assertNull(result.failure());
    }

    @Test public void onlyInitialBatchIncludesAutoWorldResolvedToContent() {
        var auto = script("auto", "content");
        result.registered(child, auto);
        assertTrue(result.flushTargets().isEmpty());
        result.batchAdded(root, List.of(script("content", "content"), auto));
        assertEquals(List.of(root), List.copyOf(result.flushTargets()));
    }

    @Test public void failedFrameIsLocalUntilInitializationSucceeds() {
        result.initializationFailed(child, new Exception("discovery"));
        assertEquals("iframe 状态同步失败：discovery", child.failure);
        result.initialized(child);
        assertTrue(child.needsRepair());
        result.runtimeFailed(child, new Exception("runtime"));
        assertEquals("框架运行环境同步失败：runtime", child.failure);
        result.registrationFailed(child, new Exception("register"));
        assertEquals("框架脚本准备失败：register", child.failure);
        assertNull(result.failure());
        assertTrue(evicted.isEmpty());

        child.initialized = true;
        child.pageFlushRegistration = "existing";
        result.initialized(child);
        assertNull(child.failure);
        assertFalse(child.needsRepair());
    }

    @Test public void onlyInitializationEvictsForMissingScriptWhileFlushRequiresGoneTarget() {
        var missing = new CdpErrors.ProtocolException(-32000, "No script found");
        result.flushFailed(child, missing);
        assertTrue(evicted.isEmpty());
        assertEquals("页面阶段初始化失败：" + missing.getMessage(), child.failure);
        result.initializationFailed(child, missing);
        var detached = new Target("detached", "");
        result.flushFailed(detached, new ExecutionException(new CdpErrors.SessionDetachedException()));
        assertEquals(List.of(child, detached), evicted);
        assertNull(result.failure());
    }

    @Test public void lastConnectionErrorKeepsItsOriginalCauseAcrossFrameFailures() {
        var gone = new CdpErrors.SessionDetachedException();
        result.initializationFailed(root, gone);
        assertEquals("早期脚本初始化失败：" + gone.getMessage(), result.failure().message());
        result.runtimeFailed(root, new Exception("runtime"));
        assertEquals("早期脚本运行环境初始化失败：runtime", result.failure().message());
        var install = new Exception("install");
        result.installationFailed(install);
        result.registrationFailed(child, new Exception("frame"));
        assertSame(install, result.failure().cause());
        assertEquals("早期脚本准备失败：install", result.failure().message());

        var wrapped = new ExecutionException(new Exception("register\nsecond line"));
        result.registrationFailed(root, wrapped);
        assertSame(wrapped, result.failure().cause());
        assertEquals("框架脚本准备失败：register", result.failure().message());
        result.flushFailed(root, gone);
        result.flushFailed(child, new Exception("frame"));
        assertSame(gone, result.failure().cause());
        assertEquals("页面阶段初始化失败：" + gone.getMessage(), result.failure().message());
        assertTrue(evicted.isEmpty());
        assertNull(root.failure);
    }
}
