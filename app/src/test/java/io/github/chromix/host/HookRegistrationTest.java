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
        boolean failSecond;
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
                                                case "unhook": removed++; return null;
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
    @Test public void namedOverloadsRollbackOnPartialInstallationFailure() {
        Framework framework = new Framework(); framework.failSecond = true;
        HookInstaller.initialize(framework.api);
        assertThrows(IllegalStateException.class, () -> HookInstaller.all(Host.class, "event",
                new HookInstaller.Callback("loader") { }));
        assertEquals(2, framework.attempts); assertEquals(1, framework.removed);
        assertEquals(java.util.Arrays.asList("loader", "loader"), framework.ids);
        assertEquals("入口不可用", HookStatus.entry("loader").state);
    }
    @Test public void menuConstructorAndMethodRollBackAndCanRetryTogether() throws Exception {
        Framework framework = new Framework();
        framework.failSecond = true;
        HookInstaller.initialize(framework.api);
        String id = "bottom_bar_menu_sheet";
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
}
