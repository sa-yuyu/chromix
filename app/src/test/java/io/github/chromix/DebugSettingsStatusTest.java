package io.github.chromix;

import io.github.chromix.adblock.AdBlockHookStatus;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.NativeDevToolsBridge;
import org.json.JSONArray;
import org.json.JSONObject;
import io.github.chromix.host.HookStatusFixture;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public final class DebugSettingsStatusTest {
    @Before @After public void resetHooks() { HookStatusFixture.resetHooks(); }

    @Test public void buildHooksStatusAggregatesHealthCountsAndSanitizesFields() throws Exception {
        HookStatusFixture.populate();
        List<HookStatus.Entry> hooks = HookStatus.all();
        int expectedDone = hooks.size() - 3; // document_dom (OK), menu_click (PENDING), settings_main (ERROR)

        List<AdBlockHookStatus.Entry> adblockHooks = List.of(
                new AdBlockHookStatus.Entry("engine", "引擎", "可用", "ok", HookStatus.Health.OK),
                new AdBlockHookStatus.Entry("connection", "入口", "已关闭", "off", HookStatus.Health.OFF),
                new AdBlockHookStatus.Entry("scriptlets", "脚本", "无规则", "none", HookStatus.Health.NO_RULES)
        );

        JSONObject status = DebugSettingsReceiver.buildHooksStatus(
                "summary\nline2",
                NativeDevToolsBridge.State.DEGRADED,
                false,
                NativeDevToolsBridge.DegradeReason.UNVERIFIED_BUILD,
                "status=inheritance_unverified",
                "prepared_dynamic",
                "not_prepared",
                ChromeNetworkPolicy.State.ACTIVE,
                true,
                ChromeNetworkPolicy.State.ACTIVE,
                false,
                true,
                "WebRTC=已生效；QUIC=已恢复默认",
                hooks,
                adblockHooks);

        assertEquals("summary line2", status.getString("summary"));

        JSONObject bridge = status.getJSONObject("nativeBridge");
        assertEquals("DEGRADED", bridge.getString("state"));
        assertFalse(bridge.getBoolean("active"));
        assertEquals("UNVERIFIED_BUILD", bridge.getString("degradeReason"));
        assertEquals("DEGRADED", bridge.getString("health"));
        assertEquals("status=inheritance_unverified", bridge.getString("status"));
        assertEquals("prepared_dynamic", bridge.getString("restoreStatus"));
        assertEquals("not_prepared", bridge.getString("downloadStatus"));

        JSONObject policy = status.getJSONObject("networkPolicy");
        assertEquals("ACTIVE", policy.getString("webRtcState"));
        assertTrue(policy.getBoolean("webRtcApplied"));
        assertEquals("ACTIVE", policy.getString("quicState"));
        assertFalse(policy.getBoolean("quicApplied"));
        assertTrue(policy.getBoolean("quicDisabledInSession"));

        JSONObject counts = status.getJSONObject("counts");
        assertEquals(2, counts.getInt("ok"));        // document_dom + engine
        assertEquals(1, counts.getInt("pending"));   // menu_click
        assertEquals(1, counts.getInt("degraded"));  // nativeBridge (UNVERIFIED_BUILD)
        assertEquals(1, counts.getInt("error"));     // settings_main
        assertEquals(expectedDone, counts.getInt("done"));
        assertEquals(1, counts.getInt("off"));       // connection
        assertEquals(1, counts.getInt("noRules"));   // scriptlets

        JSONArray hooksArr = status.getJSONArray("hooks");
        assertEquals(hooks.size(), hooksArr.length());
        boolean sawSettingsMain = false;
        for (int i = 0; i < hooksArr.length(); i++) {
            JSONObject row = hooksArr.getJSONObject(i);
            assertFalse(row.getString("error").contains("\n"));
            if ("settings_main".equals(row.getString("id"))) {
                sawSettingsMain = true;
                assertEquals("ERROR", row.getString("health"));
                assertTrue(row.getString("error").contains("IllegalStateException"));
            }
        }
        assertTrue(sawSettingsMain);
        assertEquals(3, status.getJSONArray("adblockHooks").length());
    }
}
