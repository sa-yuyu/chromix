package io.github.chromix.script;

import io.github.chromix.core.ScriptSource;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptTemplatesTest {
    @Test public void loadedTemplatesKeepOnlyRuntimeParameters() throws Exception {
        ScriptTemplates templates = ScriptTemplates.load();
        String source = templates.runtime();
        assertSame(source, ScriptSource.requireAscii(source));
        assertTrue(source.contains(Integer.toString(ScriptBridgeWire.MAX_TRANSFER_CHARS)));
        assertTrue(source.contains("__CONFIG__"));
        assertFalse(source.replace("__CONFIG__", "").matches("(?s).*__[A-Z][A-Z_]+__.*"));
        assertTrue(templates.bootstrap().contains("__URL_PATTERN__"));
        assertFalse(templates.urlPattern().isEmpty());
        assertTrue(templates.bootstrap().contains("__SCRIPT_CONFIG__"));
        assertTrue(templates.bootstrap().contains("__RUNTIME__"));
        assertTrue(templates.pagePrim().contains("__PAGE_PRIM_KEY__"));
        assertTrue(templates.pageFlush().contains("__PAGE_STAGE_SECRET__"));
        assertTrue(source.contains("isIncognito: Boolean(script.isIncognito)"));
        assertFalse(source.contains("isIncognito: false"));
        String pageFactory = templates.pageRuntimeBody();
        assertSame(pageFactory, ScriptSource.requireAscii(pageFactory));
        assertFalse(pageFactory.matches("(?s).*__[A-Z][A-Z_]+__.*"));
        assertTrue(templates.pageRuntimeKey().startsWith("prt:"));
        assertTrue(templates.pagePrim().contains("setRuntime"));
        assertTrue(templates.pagePrim().contains("createRuntime"));
    }
}
