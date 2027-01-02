// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.core.CdpErrors;
import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import io.github.chromix.script.ScriptEarlyRuntime.Target;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Owned by one refresh under the registration lock. Only connection failures block publication. */
final class ScriptRegistrationResult {
    record Failure(String message, Throwable cause) {}

    private final Consumer<Target> evict;
    private final Set<Target> flushTargets = new LinkedHashSet<>();
    private Failure failure;

    ScriptRegistrationResult(Consumer<Target> evict) {
        this.evict = evict;
    }

    void requireFlush(Target target) {
        flushTargets.add(target);
    }

    void registered(Target target, Prepared item) {
        if (item.realm.equals("page")) requireFlush(target);
    }

    void batchAdded(Target root, List<Prepared> items) {
        // The initial batch also covers the page fallback for automatic world selection.
        for (Prepared item : items) {
            if (item.realm.equals("page") || item.entry.script.autoWorld()) {
                requireFlush(root);
                return;
            }
        }
    }

    Set<Target> flushTargets() {
        return Collections.unmodifiableSet(flushTargets);
    }

    void initialized(Target target) {
        if (target.initialized) target.failure = null;
    }

    void initializationFailed(Target target, Exception error) {
        if (!target.session.isEmpty() && CdpErrors.isAlreadyRemoved(error)) evict.accept(target);
        else failed(target, "早期脚本初始化失败：", "iframe 状态同步失败：", error);
    }

    void runtimeFailed(Target target, Exception error) {
        failed(target, "早期脚本运行环境初始化失败：", "框架运行环境同步失败：", error);
    }

    void installationFailed(Exception error) {
        failure = new Failure("早期脚本准备失败：" + CdpErrors.message(error), error);
    }

    void registrationFailed(Target target, Exception error) {
        failed(target, "框架脚本准备失败：", "框架脚本准备失败：", error);
    }

    void flushFailed(Target target, Exception error) {
        // A missing script identifier alone does not imply that the frame is gone.
        if (!target.session.isEmpty() && CdpErrors.isGoneTarget(error)) evict.accept(target);
        else failed(target, "页面阶段初始化失败：", "页面阶段初始化失败：", error);
    }

    private void failed(Target target, String rootPrefix, String framePrefix, Exception error) {
        if (target.session.isEmpty()) failure = new Failure(rootPrefix + CdpErrors.message(error), error);
        else target.failure = framePrefix + CdpErrors.message(error);
    }

    Failure failure() {
        return failure;
    }
}
