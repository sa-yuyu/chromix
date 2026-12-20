// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockLogDetailsTest {
    @Test public void formatsReasonForAllEngineAndPolicyReasons() throws Exception {
        assertReason("network-rule", "block", "blocked", "命中拦截规则");
        assertReason("rule", "block", "blocked", "命中拦截规则");
        assertReason("exception", "allow", "allowed", "命中例外规则");
        assertReason("exception-rule", "allow", "allowed", "命中例外规则");
        assertReason("strict-bypass", "allow", "allowed", "严格拦截临时放行");
        assertReason("unsupported", "allow", "allowed", "不支持的请求类型");
        assertReason("no-origin", "allow", "allowed", "缺少来源文档");
        assertReason("no-match", "allow", "allowed", "未命中规则");
        assertReason("site-exception", "allow", "allowed", "本站已设为例外");
    }

    private static void assertReason(String reason, String action, String outcome, String expected) throws Exception {
        AdBlockDecision decision = AdBlockDecision.from(new JSONObject().put("action", action).put("reason", reason));
        String text = AdBlockLogDetails.details(decision, outcome);
        assertTrue("reason=" + reason + " got=" + text, text.contains("原因\u3000" + expected));
    }
}
