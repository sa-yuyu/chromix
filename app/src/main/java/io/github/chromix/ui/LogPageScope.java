// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.R;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ModuleLog.Filter;
import io.github.chromix.core.ModuleLog.Kind;
import io.github.chromix.core.ModuleLog.Level;
import io.github.chromix.core.ModuleLog.RequestStatus;
import io.github.chromix.core.ModuleLog.Scope;
import io.github.chromix.core.ModuleLog.Source;

import java.util.List;

/** An entry point can constrain every action to one script. Search and chips only narrow the visible rows. */
record LogPageScope(Scope scope, String scriptId) {
    LogPageScope {
        if (scope != Scope.SCRIPT || scriptId == null) scriptId = "";
    }

    boolean singleScript() { return !scriptId.isEmpty(); }

    int toggleLabel() {
        return switch (scope) {
            case MODULE -> R.string.log_detailed_diagnostics;
            case NETWORK -> R.string.record_network_requests;
            case SCRIPT -> R.string.log_retain_scripts;
        };
    }

    int clearLabel() {
        return switch (scope) {
            case MODULE -> R.string.log_clear_module;
            case NETWORK -> R.string.log_clear_network;
            case SCRIPT -> singleScript() ? R.string.log_clear_one_script : R.string.log_clear_scripts;
        };
    }

    enum Chip {
        ALL(R.string.all),
        ERROR(R.string.errors_label_text, Level.ERROR, null, null),
        WARNING(R.string.warnings, Level.WARN, null, null),
        INFO(R.string.log_info, Level.INFO, null, null),
        DEBUG(R.string.log_debug, Level.DEBUG, null, null),
        BLOCKED(R.string.log_blocked, null, null, RequestStatus.BLOCKED),
        ALLOWED(R.string.log_allowed, null, null, RequestStatus.ALLOWED),
        REWRITTEN(R.string.log_rewritten, null, null, RequestStatus.REWRITTEN),
        SUBSTITUTED(R.string.log_substituted, null, null, RequestStatus.SUBSTITUTED),
        FAILED(R.string.log_failed, null, null, RequestStatus.FAILED),
        OUTPUT(R.string.script_output, null, Kind.OUTPUT, null),
        EXCEPTION(R.string.errors_label_text, null, Kind.ERROR, null);

        final int label;
        final Level level;
        final Kind kind;
        final RequestStatus status;

        Chip(int label) { this(label, null, null, null); }

        Chip(int label, Level level, Kind kind, RequestStatus status) {
            this.label = label;
            this.level = level;
            this.kind = kind;
            this.status = status;
        }

        boolean matches(ModuleLog.Entry entry) {
            return (level == null || level == entry.level())
                    && (kind == null || kind == entry.kind())
                    && (status == null || status == entry.requestStatus());
        }
    }

    List<Chip> chips() {
        return switch (scope) {
            case MODULE -> List.of(Chip.ALL, Chip.ERROR, Chip.WARNING, Chip.INFO, Chip.DEBUG);
            case NETWORK -> List.of(Chip.ALL, Chip.BLOCKED, Chip.ALLOWED, Chip.REWRITTEN, Chip.SUBSTITUTED, Chip.FAILED);
            case SCRIPT -> List.of(Chip.ALL, Chip.OUTPUT, Chip.EXCEPTION);
        };
    }

    Filter all() {
        return new Filter(scope, scriptId, null, null, null, "");
    }

    Filter filter(Chip chip, String script, Source source, String type, String keyword) {
        String selected = scope == Scope.SCRIPT && !singleScript() ? script : scriptId;
        return new Filter(scope, selected, scope == Scope.SCRIPT ? null : source, chip.level, chip.kind,
                keyword.trim(), chip.status, scope == Scope.NETWORK && type != null && !type.isEmpty() ? type : null);
    }
}
