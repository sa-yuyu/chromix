package io.github.chromix.script;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptMenuRoutingTest {
    private ScriptEngine.Instance instance(String url) {
        ScriptEngine.Instance instance = new ScriptEngine.Instance(null, null, url, true);
        // All documents created from one CDP registration inherit this bridge token.
        instance.token = "shared-registration-token";
        instance.sources.put("script", "same source and menu ID in every frame");
        return instance;
    }

    @Test public void sharedRegistrationRoutesEachMenuToItsOwnInstance() {
        ScriptEngine.Instance top = instance("https://top.test/");
        ScriptEngine.Instance same = instance("https://top.test/frame");
        ScriptEngine.Instance cross = instance("https://other.test/frame");
        ScriptEngine.Instance nested = instance("https://top.test/frame");
        List<ScriptEngine.Instance> instances = List.of(top, same, cross, nested);
        for (ScriptEngine.Instance instance : instances) {
            assertSame(instance, ScriptEngine.menuTarget(instances, "script", instance.menuRoute));
            assertNull(ScriptEngine.menuTarget(instances, "another-script", instance.menuRoute));
        }
        assertNotEquals(same.menuRoute, nested.menuRoute);
        assertNull(ScriptEngine.menuTarget(instances, "script", top.token));
        assertNull(ScriptEngine.menuTarget(instances, "script", ""));
    }

    @Test public void staleRoutesCannotReachAReplacementOrAnotherTab() {
        ScriptEngine.Instance old = instance("https://top.test/frame");
        ScriptEngine.Instance replacement = instance(old.url);
        ScriptEngine.Instance anotherTab = instance(old.url);
        var duringReplay = List.of(old, replacement);
        old.suspended = true;
        assertNull(ScriptEngine.menuTarget(duringReplay, "script", old.menuRoute));
        old.suspended = false;
        old.stopped = true;
        assertNull(ScriptEngine.menuTarget(duringReplay, "script", old.menuRoute));
        assertSame(replacement, ScriptEngine.menuTarget(duringReplay, "script", replacement.menuRoute));
        assertNull(ScriptEngine.menuTarget(List.of(replacement), "script", old.menuRoute));
        assertNull(ScriptEngine.menuTarget(List.of(anotherTab), "script", replacement.menuRoute));
        assertSame(replacement, ScriptEngine.menuTarget(List.of(replacement), "script", replacement.menuRoute));
    }
}
