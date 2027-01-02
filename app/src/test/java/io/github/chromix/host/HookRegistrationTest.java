package io.github.chromix.host;

import java.lang.reflect.Proxy;
import java.lang.reflect.Executable;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import io.github.libxposed.api.XposedInterface;
import static org.junit.Assert.*;

public final class HookRegistrationTest {
    static class Host { void event(int value) { } void event(String value) { } }
    static final class Framework {
        final List<String> ids = new ArrayList<>();
        int attempts, removed;
        boolean failSecond, failRemoval;
        boolean wrongTarget, wrongId;
        final List<XposedInterface.Hooker> callbacks = new ArrayList<>();
        final XposedInterface api = (XposedInterface) Proxy.newProxyInstance(
                XposedInterface.class.getClassLoader(), new Class<?>[]{XposedInterface.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getApiVersion")) return 102;
                    if (method.getName().equals("log")) return null;
                    if (method.getName().equals("hook")) return builder((Executable) args[0]);
                    throw new UnsupportedOperationException(method.getName());
                });
        private Object builder(Executable executable) {
            String[] id = {null};
            return Proxy.newProxyInstance(XposedInterface.class.getClassLoader(),
                    new Class<?>[]{XposedInterface.HookBuilder.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "setId": id[0] = (String) args[0]; ids.add(id[0]); return proxy;
                            case "setExceptionMode": assertEquals(XposedInterface.ExceptionMode.PROTECTIVE, args[0]); return proxy;
                            case "intercept":
                                if (++attempts == 2 && failSecond) throw new IllegalStateException("registration failed");
                                callbacks.add((XposedInterface.Hooker) args[0]);
                                return Proxy.newProxyInstance(XposedInterface.class.getClassLoader(),
                                        new Class<?>[]{XposedInterface.HookHandle.class}, (handle, operation, values) -> {
                                            switch (operation.getName()) {
                                                case "getExecutable": return wrongTarget ? null : executable;
                                                case "getId": return wrongId ? "another_hook" : id[0];
                                                case "unhook":
                                                    if (failRemoval) throw new IllegalStateException("busy");
                                                    removed++;
                                                    return null;
                                                case "hashCode": return System.identityHashCode(handle);
                                                case "equals": return handle == values[0];
                                                default: throw new UnsupportedOperationException(operation.getName());
                                            }
                                        });
                            default: throw new UnsupportedOperationException(method.getName());
                        }
                    });
        }
    }
    @Test public void disablingRetiresRegistrationChecks() throws Exception {
        Framework framework = new Framework();
        HookInstaller.initialize(framework.api);
        String id = "omnibox_publish";
        var handle = HookInstaller.method(Host.class.getDeclaredMethod("event", int.class),
                new HookInstaller.Callback(id) {});
        handle.unhook();
        HookStatus.disabled(id);
        assertEquals(0, HookStatus.entry(id).registered);
        assertEquals(HookStatus.Health.OFF, HookStatus.entry(id).health);
    }

    @Test public void optionalGroupReleasesOnlyItsOwnListenersAndCanReopen() throws Exception {
        Framework framework = new Framework();
        HookInstaller.initialize(framework.api);
        var shared = Host.class.getDeclaredMethod("event", int.class);
        var local = Host.class.getDeclaredMethod("event", String.class);
        var owner = HookInstaller.sharedMethod(shared, new HookInstaller.Callback("document_navigation") {});
        String id = "bottom_bar_nav_sync";
        var callback = new HookInstaller.Callback(id) {};
        java.util.Map<Executable, HookInstaller.Callback> methods = java.util.Map.of(shared, callback, local, callback);
        try {
            for (int i = 1; i <= 2; i++) {
                HookInstaller.optionalGroup(methods, shared);
                HookInstaller.optionalGroup(methods, shared);
                assertEquals(i + 1, framework.attempts);
                assertEquals(2, HookStatus.entry(id).registered);
                assertTrue(HookInstaller.disable(id));
                assertEquals(i, framework.removed);
                assertEquals(0, HookStatus.entry(id).registered);
                assertTrue(HookStatus.isInstalled("document_navigation"));
            }
        } finally {
            HookInstaller.disable(id);
            owner.run();
        }
        assertEquals(3, framework.removed);
    }

    @Test public void dynamicTargetFollowsGroupLifetimeAndCanRetryAfterFailure() throws Exception {
        Framework framework = new Framework();
        HookInstaller.initialize(framework.api);
        String id = "omnibox_site_search_add";
        var callback = new HookInstaller.Callback(id) {};
        var base = Host.class.getDeclaredMethod("event", int.class);
        var dynamic = Host.class.getDeclaredMethod("event", String.class);
        try {
            assertThrows(IllegalStateException.class, () -> HookInstaller.optionalAdditional(dynamic, callback));
            HookInstaller.optionalMethod(base, callback);
            framework.failSecond = true;
            assertThrows(IllegalStateException.class, () -> HookInstaller.optionalAdditional(dynamic, callback));
            assertTrue(HookInstaller.disable(id));
            assertEquals(1, framework.removed);
            for (int i = 1; i <= 2; i++) {
                HookInstaller.optionalMethod(base, callback);
                HookInstaller.optionalAdditional(dynamic, callback);
                assertEquals(2, HookStatus.entry(id).registered);
                assertTrue(HookInstaller.disable(id));
                assertEquals(1 + 2 * i, framework.removed);
                assertEquals(0, HookStatus.entry(id).registered);
            }
        } finally {
            HookInstaller.disable(id);
        }
    }

    @Test public void failedRemovalKeepsTheHandleForRetry() throws Exception {
        Framework framework = new Framework();
        HookInstaller.initialize(framework.api);
        var method = Host.class.getDeclaredMethod("event", int.class);
        String id = "omnibox_build";
        var callback = new HookInstaller.Callback(id) {};
        HookInstaller.optionalGroup(java.util.Map.of(method, callback), method);
        framework.failRemoval = true;
        assertFalse(HookInstaller.disable(id));
        assertEquals(HookStatus.Health.ERROR, HookStatus.entry(id).health);
        assertThrows(IllegalStateException.class, () -> HookInstaller.optionalMethod(method, callback));
        assertEquals(1, framework.attempts);
        framework.failRemoval = false;
        assertTrue(HookInstaller.disable(id));
        assertEquals(1, framework.removed);
    }

    @Test public void failedGroupKeepsUnremovedHandlesUntilCleanupSucceeds() throws Exception {
        Framework framework = new Framework();
        HookInstaller.initialize(framework.api);
        String id = "omnibox_engine_bar";
        var callback = new HookInstaller.Callback(id) {};
        var first = Host.class.getDeclaredMethod("event", int.class);
        var second = Host.class.getDeclaredMethod("event", String.class);
        var methods = new java.util.LinkedHashMap<Executable, HookInstaller.Callback>();
        methods.put(first, callback);
        methods.put(second, callback);
        framework.failSecond = framework.failRemoval = true;
        try {
            assertThrows(IllegalStateException.class, () -> HookInstaller.optionalGroup(methods, first));
            assertEquals(HookStatus.Health.ERROR, HookStatus.entry(id).health);
            assertThrows(IllegalStateException.class, () -> HookInstaller.optionalGroup(methods, first));
            assertEquals(2, framework.attempts);
            framework.failRemoval = false;
            HookInstaller.optionalGroup(methods, first);
            assertEquals(1, framework.removed);
            assertEquals(2, HookStatus.entry(id).registered);
            assertEquals(4, framework.attempts);
        } finally {
            framework.failRemoval = false;
            assertTrue(HookInstaller.disable(id));
        }
        assertEquals(3, framework.removed);
    }

    @Test public void namedOverloadsRollbackOnPartialInstallationFailure() {
        Framework framework = new Framework(); framework.failSecond = true;
        HookInstaller.initialize(framework.api);
        assertThrows(IllegalStateException.class, () -> HookInstaller.all(Host.class, "event",
                new HookInstaller.Callback("loader") { }));
        assertEquals(2, framework.attempts); assertEquals(1, framework.removed);
        assertEquals(java.util.Arrays.asList("loader", "loader"), framework.ids);
        assertEquals("入口不可用", HookStatus.entry("loader").state);
    }
    @Test public void constructorAndMethodRollBackAndCanRetryTogether() throws Exception {
        Framework framework = new Framework();
        framework.failSecond = true;
        HookInstaller.initialize(framework.api);
        String id = "menu_build";
        var callback = new HookInstaller.Callback(id) {};
        var hooks = new java.util.LinkedHashMap<Executable, HookInstaller.Callback>();
        hooks.put(Host.class.getDeclaredConstructor(), callback);
        hooks.put(Host.class.getDeclaredMethod("event", int.class), callback);
        assertThrows(IllegalStateException.class, () -> HookInstaller.group(hooks));
        assertEquals(1, framework.removed);
        assertFalse(HookStatus.isInstalled(id));
        assertEquals(2, HookInstaller.group(hooks).size());
        assertTrue(HookStatus.isInstalled(id));
        assertEquals(4, framework.attempts);
    }

    @Test public void missingClassIsReportedAgainstItsLogicalHook() {
        Framework framework = new Framework(); HookInstaller.initialize(framework.api);
        assertThrows(HostReflection.Failure.class, () -> HookInstaller.find("missing.chrome.Host",
                getClass().getClassLoader(), "event", new HookInstaller.Callback("menu_build") { }));
        assertEquals(0, framework.attempts);
        assertEquals("入口不可用", HookStatus.entry("menu_build").state);
        assertTrue(HookStatus.entry("menu_build").target.contains("missing.chrome.Host"));
    }

    @Test public void readOnlyChecksValidateTheReturnedHandleWithoutRehooking() {
        Framework framework = new Framework(); HookInstaller.initialize(framework.api);
        HookInstaller.find(Host.class, "event", int.class, new HookInstaller.Callback("menu_build") { });
        HookStatus.check();
        assertEquals("入口可用 · 待触发验证", HookStatus.entry("menu_build").state);
        framework.wrongTarget = true; HookStatus.check();
        assertEquals("入口检查失败", HookStatus.entry("menu_build").state);
        framework.wrongTarget = false; framework.wrongId = true; HookStatus.check();
        assertEquals("入口检查失败", HookStatus.entry("menu_build").state);
        framework.wrongId = false; HookStatus.check();
        assertEquals("入口可用 · 待触发验证", HookStatus.entry("menu_build").state);
        assertEquals(1, framework.attempts); assertEquals(0, framework.removed);
    }

    @Test public void callbackResultsAndCaughtErrorsReachTheStatusPage() throws Throwable {
        Framework framework = new Framework(); HookInstaller.initialize(framework.api);
        boolean[] fail = {true};
        HookInstaller.find(Host.class, "event", int.class, new HookInstaller.Callback("menu_build") {
            @Override protected void afterCall(HookInstaller.Call call) {
                if (fail[0]) HookInstaller.error(new UnsupportedOperationException("private.example"));
            }
        });
        XposedInterface.Chain chain = (XposedInterface.Chain) Proxy.newProxyInstance(
                XposedInterface.class.getClassLoader(), new Class<?>[]{XposedInterface.Chain.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "getThisObject" -> new Host();
                        case "getArgs" -> java.util.List.of(1);
                        case "proceed" -> "host";
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
        assertEquals("host", framework.callbacks.get(0).intercept(chain)); HookStatus.check();
        assertEquals("回调异常", HookStatus.entry("menu_build").state);
        assertFalse(HookStatus.entry("menu_build").details().contains("private.example"));
        fail[0] = false;
        assertEquals("host", framework.callbacks.get(0).intercept(chain));
        assertEquals("回调正常", HookStatus.entry("menu_build").state);
    }

    @Test public void sharedMethodIsolatesFailuresAndCleanup() throws Throwable {
        Framework framework = new Framework();
        HookInstaller.initialize(framework.api);
        var event = Host.class.getDeclaredMethod("event", int.class);
        var events = new ArrayList<String>();
        var first = HookInstaller.sharedMethod(event, new HookInstaller.Callback("document_navigation") {
            @Override protected void beforeCall(HookInstaller.Call call) {
                events.add("outer");
                call.cleanup = () -> events.add("restore outer");
                call.args[0] = "edited";
            }
            @Override protected void afterCall(HookInstaller.Call call) { events.add("after outer"); }
        });
        var second = HookInstaller.sharedMethod(event, new HookInstaller.Callback("bottom_bar_nav_sync") {
            @Override protected void beforeCall(HookInstaller.Call call) {
                events.add("inner " + call.args[0]);
                call.cleanup = () -> events.add("restore inner");
                throw new IllegalStateException();
            }
        });
        try {
            var chain = new HookInstallerTest.Chain();
            var dispatch = framework.callbacks.get(0);
            assertEquals(1, framework.attempts);
            assertEquals("host", dispatch.intercept(chain));
            assertEquals(1, chain.calls);
            assertEquals("edited", chain.received[0]);
            assertEquals(List.of("outer", "inner edited", "restore inner", "after outer", "restore outer"), events);
            HookStatus.check();
            assertEquals("回调正常", HookStatus.entry("document_navigation").state);
            assertEquals("回调异常", HookStatus.entry("bottom_bar_nav_sync").state);
            events.clear();
            chain.failure = new IllegalArgumentException();
            assertSame(chain.failure, assertThrows(IllegalArgumentException.class, () -> dispatch.intercept(chain)));
            assertEquals(2, chain.calls);
            assertEquals("restore outer", events.get(events.size() - 1));
            first.run();
            assertEquals(0, framework.removed);
            chain.failure = null;
            events.clear();
            assertEquals("host", dispatch.intercept(chain));
            assertEquals(List.of("inner argument", "restore inner"), events);
        } finally {
            first.run();
            second.run();
        }
        assertEquals(1, framework.removed);
    }

    @Test public void sharedGroupRollbackLeavesOriginalListenerActive() throws Throwable {
        Framework framework = new Framework();
        framework.failSecond = true;
        HookInstaller.initialize(framework.api);
        var event = Host.class.getDeclaredMethod("event", int.class);
        var remove = HookInstaller.sharedMethod(event, new HookInstaller.Callback("omnibox_engine_bar") {
            @Override protected void afterCall(HookInstaller.Call call) { call.setResult("original"); }
        });
        try {
            var group = new java.util.LinkedHashMap<Executable, HookInstaller.Callback>();
            var other = new HookInstaller.Callback("bottom_address_content") {
                @Override protected void beforeCall(HookInstaller.Call call) { call.setResult("skip"); }
            };
            group.put(event, other);
            group.put(Host.class.getDeclaredMethod("event", String.class), other);
            assertThrows(IllegalStateException.class, () -> HookInstaller.sharedGroup(group, event));
            assertEquals(0, framework.removed);
            var chain = new HookInstallerTest.Chain();
            assertEquals("original", framework.callbacks.get(0).intercept(chain));
            assertEquals(1, chain.calls);
            assertTrue(HookStatus.isInstalled("omnibox_engine_bar"));
            assertFalse(HookStatus.isInstalled("bottom_address_content"));
        } finally {
            remove.run();
        }
        assertEquals(1, framework.removed);
    }
}
