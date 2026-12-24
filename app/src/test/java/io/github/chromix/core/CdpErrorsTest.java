// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.junit.Test;

public final class CdpErrorsTest {
    @Test public void diagnosticsRetainBothLocalAttemptsAndExcludeExceptionMessages() {
        var failure = new CdpErrors.ServiceUnavailableException("建立本地连接 · ECONNREFUSED",
                "校验服务归属 · 未知", new IOException("private source"));
        String details = CdpErrors.diagnostic(new CompletionException(failure));
        assertTrue(details, details.contains("进程入口　建立本地连接 · ECONNREFUSED"));
        assertTrue(details, details.contains("默认入口　校验服务归属 · 未知"));
        assertTrue(details, details.contains("ServiceUnavailableException → IOException"));
        assertFalse(details.contains("private"));
        String fields = CdpErrors.fields(new CompletionException(failure));
        assertTrue(fields, fields.contains("status=process_connect_ECONNREFUSED"));
        assertTrue(fields, fields.contains("result=default_peer_unknown"));
        assertFalse(fields.contains("private"));
        assertFalse(CdpErrors.fields(new CdpErrors.ServiceUnavailableException(
                "private · secret", "private", null)).contains("private"));
        assertEquals("未知", CdpErrors.allowedCode("unexpected"));
        assertEquals("EPIPE", CdpErrors.allowedCode("EPIPE"));
        assertEquals("未知", CdpErrors.systemError(new IOException("ECONNRESET private source")));
    }

    @Test public void diagnosticsKeepOnlyProtocolCodeAndSafeEvidence() {
        var failure = new CdpErrors.ProtocolException(-32602, "private protocol data");
        String details = CdpErrors.diagnostic(failure);
        assertTrue(details, details.contains("-32602"));
        assertFalse(details.contains("private"));
        assertEquals("private protocol data", failure.protocolMessage);
        assertTrue(CdpErrors.fields(failure).contains("status=-32602"));
        assertFalse(CdpErrors.fields(failure).contains("private"));
        assertTrue(CdpErrors.fields(new java.net.SocketTimeoutException("private")).contains("timeout=true"));
    }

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
