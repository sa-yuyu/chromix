package io.github.chromix.script;

import org.junit.Test;
import static org.junit.Assert.*;

public class ScriptOperationTest {
    private static UserScript grant(String grant) {
        return UserScript.parse("// ==UserScript==\n// @name Test\n// @match https://example.test/*\n// @grant "
                + grant + "\n// ==/UserScript==\nvoid 0;");
    }

    @Test public void relatedMessagesRequireTheirOwnCapability() {
        UserScript xhr = grant("GM.xmlHttpRequest"), download = grant("GM_download");
        assertEquals(ScriptOperation.ABORT, ScriptOperation.authorize("abort", xhr));
        assertEquals(ScriptOperation.ABORT, ScriptOperation.authorize("abort", download));
        assertEquals(ScriptOperation.DOWNLOAD_CHUNK, ScriptOperation.authorize("downloadChunk", download));
        assertThrows(IllegalArgumentException.class, () -> ScriptOperation.authorize("downloadChunk", xhr));
        assertThrows(IllegalArgumentException.class, () -> ScriptOperation.authorize("abort", grant("none")));
        assertThrows(IllegalArgumentException.class, () -> ScriptOperation.authorize("future", download));
        assertThrows(IllegalArgumentException.class, () -> ScriptOperation.authorize("closeSelf", grant("GM.openInTab")));
        assertThrows(IllegalArgumentException.class, () -> ScriptOperation.authorize("notificationOpen", grant("GM_log")));
    }

    @Test public void resetAndDeletionKeepSeparateGrants() {
        UserScript write = grant("GM.setValue"), remove = grant("GM_deleteValues");
        ScriptOperation.checkValues(write, true, false);
        ScriptOperation.checkValues(remove, false, true);
        assertThrows(IllegalArgumentException.class, () -> ScriptOperation.checkValues(write, true, true));
        assertThrows(IllegalArgumentException.class, () -> ScriptOperation.checkValues(remove, true, false));
        assertThrows(IllegalArgumentException.class, () -> ScriptOperation.authorize("values", grant("GM.getValue")));
    }
}
