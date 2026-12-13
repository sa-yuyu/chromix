// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.junit.Test;

public final class CdpErrorsTest {
    @Test public void startupRetryUsesWrappedTypeInsteadOfLocalizedDescription() {
        Throwable unavailable = new CdpErrors.ServiceUnavailableException("Service unavailable", null);
        assertTrue(CdpErrors.isServiceUnavailable(new CompletionException(new ExecutionException(unavailable))));
        assertFalse(CdpErrors.isServiceUnavailable(new IOException("Chrome 本地脚本预注册服务不可用")));
        assertFalse(CdpErrors.isServiceUnavailable(null));
    }

    @Test public void goneTargetUsesSessionDetachedTypeInsteadOfLocalizedDescription() {
        assertTrue(CdpErrors.isGoneTarget(new CdpErrors.SessionDetachedException()));
        assertTrue(CdpErrors.isGoneTarget(new IOException("wrapped", new CdpErrors.SessionDetachedException())));
        assertTrue(CdpErrors.isGoneTarget(new CdpErrors.ProtocolException(-32001, "Session with given id not found")));
        assertFalse(CdpErrors.isGoneTarget(new IOException("iframe 已分离")));
        assertFalse(CdpErrors.isGoneTarget(null));
    }
}
