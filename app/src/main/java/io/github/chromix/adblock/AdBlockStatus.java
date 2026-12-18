// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.content.res.Resources;
import io.github.chromix.R;
import io.github.chromix.adblock.AdBlockConnections.Tab;
import java.util.*;
import org.json.JSONArray;

final class AdBlockStatus {
    private final AdBlockService service;
    private final List<Tab> tabs;

    AdBlockStatus(AdBlockService service, List<Tab> tabs) {
        this.service = service;
        this.tabs = tabs;
    }

    String summary() {
        int connected = 0, retrying = 0;
        for (Tab tab : tabs) {
            if (tab.session != null && tab.session.ready) connected++;
            else if (tab.lastFailure != null) retrying++;
        }
        return service.status + "\n已连接 " + connected + " 个普通标签页" + (retrying == 0 ? "" : "，" + retrying + " 个正在重连");
    }
    String briefStatus(Resources strings) {
        if (service.config == null) return strings.getString(R.string.filter_config_unavailable);
        if (!service.config.optBoolean("enabled")) return strings.getString(R.string.disabled);
        if (service.preparing) return service.preparingLabel(strings);
        AdBlockEngine current = service.engine;
        if (current == null || current.failed) return strings.getString(R.string.filter_not_ready);
        return strings.getString(R.string.filter_running);
    }
    String tabStatus(Object contents, String site, Resources strings) {
        if (service.config == null || !service.config.optBoolean("enabled") || service.preparing || service.engine == null || service.engine.failed) {
            return briefStatus(strings);
        }
        JSONArray disabled = service.config.optJSONArray("disabledSites");
        for (int i = 0; disabled != null && i < disabled.length(); i++) {
            if (site.equalsIgnoreCase(disabled.optString(i))) return strings.getString(R.string.filter_paused);
        }
        for (Tab tab : tabs) if (contents != null && tab.contents.get() == contents) {
            if (tab.session != null && tab.session.ready) return strings.getString(R.string.filter_active);
            return tab.lastFailure == null ? strings.getString(R.string.filter_connecting) : strings.getString(R.string.filter_reconnecting);
        }
        return strings.getString(R.string.filter_wait);
    }
    List<AdBlockHookStatus.Entry> hookStatus() {
        List<AdBlockHookStatus.Tab> snapshots = new ArrayList<>();
        for (Tab tab : tabs) {
            AdBlockSession session = tab.session;
            snapshots.add(new AdBlockHookStatus.Tab(tab.id, session != null && session.ready,
                    tab.lastFailure != null ? tab.lastFailure : session == null ? null : session.failure,
                    session == null ? 0 : session.observedRequests, session == null ? 0 : session.confirmedRequests,
                    session == null ? 0 : session.failOpenRequests,
                    session == null ? "尚未连接" : session.cosmeticStatus(),
                    session == null ? "尚未连接" : session.scriptletStatus(), session != null && session.scriptletsFailed()));
        }
        AdBlockEngine current = service.engine;
        return AdBlockHookStatus.entries(service.config != null && service.config.optBoolean("enabled"), service.preparing,
                current != null && !current.failed, service.status, Math.max(0, service.ruleCount()),
                current == null ? 0 : -1, snapshots);
    }
    String details() {
        StringBuilder out = new StringBuilder(summary());
        AdBlockEngine current = service.engine;
        if (current != null) out.append("\n网络规则：").append(current.status.optInt("networkRules"))
                .append("\n外观规则（含过程式和 Scriptlet）：").append(current.status.optInt("cosmeticRules"));
        for (Tab tab : tabs) {
            if (tab.session != null && tab.session.ready)
                out.append("\n标签页 ").append(tab.id).append("：").append(tab.session.cosmeticStatus()).append("；").append(tab.session.scriptletStatus());
            else if (tab.lastFailure != null)
                out.append("\n标签页 ").append(tab.id).append(" 等待重连：").append(tab.lastFailure);
        }
        return out.toString();
    }
}
