package io.github.chromix.host;

import java.lang.reflect.Executable;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import io.github.libxposed.api.XposedInterface;
import static org.junit.Assert.*;

public final class HookInstallerTest {
    private static class Chain implements XposedInterface.Chain {
        int calls;
        Object result = "host";
        Throwable failure;
        Object[] received;
        public Executable getExecutable() { throw new UnsupportedOperationException(); }
        public Object getThisObject() { return this; }
        public List<Object> getArgs() { return Collections.singletonList("argument"); }
        public Object getArg(int index) { return getArgs().get(index); }
        public Object proceed() throws Throwable { return proceed(getArgs().toArray()); }
        public Object proceed(Object[] args) throws Throwable {
            calls++; received = args.clone(); if (failure != null) throw failure; return result;
        }
        public Object proceedWith(Object owner) throws Throwable { return proceed(); }
        public Object proceedWith(Object owner, Object[] args) throws Throwable { return proceed(args); }
    }
    @Test public void beforeFailureRestoresArgumentsAndDoesNotSkipOrRepeatHost() throws Throwable {
        Chain chain = new Chain();
        HookInstaller.Callback callback = new HookInstaller.Callback("menu_click") {
            protected void beforeCall(HookInstaller.Call call) {
                call.args[0] = "modified"; call.setResult("replacement"); throw new IllegalStateException();
            }
        };
        assertEquals("host", callback.intercept(chain)); assertEquals(1, chain.calls);
        assertArrayEquals(new Object[]{"argument"}, chain.received);
    }
    @Test public void afterFailureRestoresHostResult() throws Throwable {
        Chain chain = new Chain();
        HookInstaller.Callback callback = new HookInstaller.Callback("menu_click") {
            protected void afterCall(HookInstaller.Call call) { call.setResult("changed"); throw new IllegalArgumentException(); }
        };
        assertEquals("host", callback.intercept(chain)); assertEquals(1, chain.calls);
    }
    @Test public void hostThrowableSurvivesFailingAfterCallback() {
        Chain chain = new Chain(); chain.failure = new IllegalStateException("host");
        HookInstaller.Callback callback = new HookInstaller.Callback("menu_click") {
            protected void afterCall(HookInstaller.Call call) {
                assertSame(chain.failure, call.getThrowable()); call.setResult("changed"); throw new IllegalArgumentException();
            }
        };
        assertSame(chain.failure, assertThrows(Throwable.class, () -> callback.intercept(chain)));
        assertEquals(1, chain.calls);
    }
    @Test public void hostFailureAloneIsNotRecordedAsModuleCallbackFailure() {
        HookStatus.attempting("menu_build", "Host#menu()"); HookStatus.installed("menu_build");
        String previousError = HookStatus.entry("menu_build").error;
        Chain chain = new Chain(); chain.failure = new IllegalStateException("host");
        HookInstaller.Callback callback = new HookInstaller.Callback("menu_build") { };
        assertSame(chain.failure, assertThrows(Throwable.class, () -> callback.intercept(chain)));
        assertEquals(previousError, HookStatus.entry("menu_build").error);
    }
    @Test public void explicitVoidReplacementSkipsHostAndStillRunsAfterCallback() throws Throwable {
        Chain chain = new Chain(); int[] after = {0};
        HookInstaller.Callback callback = new HookInstaller.Callback("menu_click") {
            protected void beforeCall(HookInstaller.Call call) { call.setResult(null); }
            protected void afterCall(HookInstaller.Call call) { after[0]++; assertNull(call.getResult()); }
        };
        assertNull(callback.intercept(chain)); assertEquals(0, chain.calls); assertEquals(1, after[0]);
    }
    @Test public void retiredGenerationSkipsInFlightAfterAndSubsequentHooks() throws Throwable {
        XposedInterface api = (XposedInterface) java.lang.reflect.Proxy.newProxyInstance(
                XposedInterface.class.getClassLoader(), new Class<?>[]{XposedInterface.class},
                (proxy, method, args) -> XposedInterface.API_102);
        int[] before = {0}, after = {0}, cleanups = {0};
        HookInstaller.Callback callback = new HookInstaller.Callback("menu_click") {
            protected void beforeCall(HookInstaller.Call call) {
                before[0]++;
                call.cleanup = () -> cleanups[0]++;
            }
            protected void afterCall(HookInstaller.Call call) { after[0]++; }
        };
        Chain host = new Chain() {
            public Object proceed(Object[] arguments) throws Throwable {
                HookInstaller.retire();
                return super.proceed(arguments);
            }
        };
        try {
            assertEquals("host", callback.intercept(host));
            assertEquals("host", callback.intercept(host));
            assertEquals(2, host.calls);
            assertEquals(1, before[0]);
            assertEquals(0, after[0]);
            assertEquals(1, cleanups[0]);
        } finally { HookInstaller.initialize(api); }
    }

    @Test public void nestedCallbackRestoresOuterErrorAttribution() throws Throwable {
        HookInstaller.Callback inner = new HookInstaller.Callback("menu_build") { };
        HookInstaller.Callback outer = new HookInstaller.Callback("menu_click") {
            protected void beforeCall(HookInstaller.Call call) throws Throwable {
                inner.intercept(new Chain()); HookInstaller.error(new UnsupportedOperationException());
            }
        };
        outer.intercept(new Chain());
        assertTrue(HookStatus.entry("menu_click").error.contains("UnsupportedOperationException"));
        String previousError = HookStatus.entry("menu_click").error;
        HookInstaller.error(new NullPointerException());
        assertEquals(previousError, HookStatus.entry("menu_click").error);
    }
}
