// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.R;
import java.io.IOException;
import java.net.SocketTimeoutException;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptInstallControllerTest {
    @Test public void distinguishesValidationErrorsFromDownloadFailures() {
        assertEquals(R.string.script_validation_failed,
                ScriptInstallController.errorTitleRes(new IllegalArgumentException("无效的 @match")));
        assertEquals(R.string.download_failed,
                ScriptInstallController.errorTitleRes(new IOException("HTTP 502")));
        assertEquals(R.string.download_failed,
                ScriptInstallController.errorTitleRes(new SocketTimeoutException("timeout")));
    }
}
