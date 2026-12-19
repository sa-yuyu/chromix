package io.github.chromix.host;


import io.github.chromix.core.ChromixPolicy;
import java.lang.reflect.Executable;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.HookHandle;

/** Named API 102 hooks; callback failures never retry the host or swallow its exception. */
public final class HookInstaller {
    private static final ThreadLocal<Invocation> current = new ThreadLocal<>();
    private static final class Invocation {
        final String id;
        final HookStatus.Target target;
        Throwable failure;
        Invocation(String id, HookStatus.Target target) { this.id = id; this.target = target; }
        void error(Throwable failure) {
            this.failure = failure;
            if (target == null) HookStatus.error(id, failure);
            else HookStatus.error(target, failure);
        }
    }
    private static volatile XposedInterface framework;

    // Chrome R8 specializes MessageCallback to a concrete Custom Tabs class.
    // Only used to enable receipt on ports whose onMessage we consume ourselves.
    static Object messageCallbackMarker(Class<?> type) throws ReflectiveOperationException {
        return framework.getInvoker(Object.class.getConstructor()).newInstanceSpecial(type);
    }

    public static void initialize(XposedInterface api) {
        if (api.getApiVersion() < XposedInterface.API_102) throw new IllegalStateException("API 102 required");
        framework = api;
    }
    public static void log(String message) {
        XposedInterface api = framework;
        if (api != null) api.log(4, ChromixPolicy.LOG_TAG, message);
    }

    public static final class Call {
        public final Object thisObject;
        public final Object[] args;
        /** Restore temporary host state after processing the host result or exception. */
        public interface Cleanup { void run() throws Exception; }
        public Cleanup cleanup;
        private Object result;
        private Throwable throwable;
        private boolean returnEarly;
        public Call(Object owner, Object[] args) { thisObject = owner; this.args = args; }
        public Object getResult() { return result; }
        public boolean hasThrowable() { return throwable != null; }
        public Throwable getThrowable() { return throwable; }
        public void setResult(Object value) { result = value; throwable = null; returnEarly = true; }
        private void outcome(Object value, Throwable failure) { result = value; throwable = failure; returnEarly = false; }
    }
    public abstract static class Callback implements XposedInterface.Hooker {
        public final String id;
        private final boolean hasBefore;
        private final boolean hasAfter;
        protected Callback(String id) {
            this.id = id;
            Class<?> type = getClass();
            hasBefore = overrides(type, "beforeCall");
            hasAfter = overrides(type, "afterCall");
        }
        private static boolean overrides(Class<?> type, String name) {
            for (Class<?> cursor = type; cursor != null && cursor != Callback.class; cursor = cursor.getSuperclass()) {
                try {
                    cursor.getDeclaredMethod(name, Call.class);
                    return true;
                } catch (NoSuchMethodException ignored) { }
            }
            return false;
        }
        protected void beforeCall(Call call) throws Throwable { }
        boolean alternativeEntry() { return false; }
        protected void afterCall(Call call) throws Throwable { }
        @Override public final Object intercept(XposedInterface.Chain chain) throws Throwable {
            return intercept(chain, null);
        }
        private Object intercept(XposedInterface.Chain chain, HookStatus.Target target) throws Throwable {
            if (!hasBefore && !hasAfter) {
                Object result = chain.proceed();
                if (target != null) HookStatus.completed(target, null);
                return result;
            }
            Invocation invocation = new Invocation(id, target);
            Call call = new Call(chain.getThisObject(), chain.getArgs().toArray());
            if (hasBefore) {
                Object[] originalArgs = call.args.length > 0 ? call.args.clone() : null;
                try { invoke(call, true, invocation); }
                catch (Throwable failure) {
                    record(invocation, failure);
                    if (originalArgs != null) System.arraycopy(originalArgs, 0, call.args, 0, originalArgs.length);
                    call.outcome(null, null);
                }
            }
            if (!call.returnEarly) {
                try { call.outcome(hasBefore ? chain.proceed(call.args) : chain.proceed(), null); }
                catch (Throwable hostFailure) { call.outcome(null, hostFailure); }
            }
            if (hasAfter) {
                Object previousResult = call.result;
                Throwable previousFailure = call.throwable;
                try { invoke(call, false, invocation); }
                catch (Throwable failure) { record(invocation, failure); call.outcome(previousResult, previousFailure); }
            }
            if (call.cleanup != null) {
                try { call.cleanup.run(); }
                catch (Throwable failure) { record(invocation, failure); }
            }
            if (target != null) HookStatus.completed(target, invocation.failure);
            if (call.throwable != null) throw call.throwable;
            return call.result;
        }
        private void invoke(Call call, boolean before, Invocation invocation) throws Throwable {
            Invocation previous = current.get(); current.set(invocation);
            try { if (before) beforeCall(call); else afterCall(call); }
            finally { if (previous == null) current.remove(); else current.set(previous); }
        }
        private void record(Invocation invocation, Throwable failure) {
            invocation.error(failure);
            // Avoid exception messages that may contain a browsing URL or page data.
            try { log("HOOK_CALLBACK id=" + id + " type=" + failure.getClass().getName()); }
            catch (Throwable ignored) { /* Diagnostics must not replace the host outcome. */ }
        }
    }
    private interface Installation<T> { T install(); }
    private static <T> T install(Callback callback, String target, Installation<T> action) {
        HookStatus.attempting(callback.id, target);
        try { T result = action.install(); HookStatus.installed(callback.id); return result; }
        catch (RuntimeException | Error failure) { HookStatus.failed(callback.id, failure); throw failure; }
    }
    public static HookHandle find(Class<?> type, String method, Object... parameters) {
        Callback callback = callback(parameters);
        return install(callback, signature(type.getName(), method, parameters),
                () -> register(HostReflection.findMethodExact(type, method, types(parameters)), callback));
    }
    public static HookHandle find(String type, ClassLoader loader, String method, Object... parameters) {
        Callback callback = callback(parameters);
        return install(callback, signature(type, method, parameters), () -> register(
                HostReflection.findMethodExact(HostReflection.findClass(type, loader), method, types(parameters)), callback));
    }
    public static HookHandle method(Member member, Callback callback) {
        return install(callback, member.toString(), () -> {
            if (!(member instanceof Executable executable)) throw new IllegalArgumentException("Expected executable");
            return register(executable, callback);
        });
    }
    static Set<HookHandle> group(java.util.Map<Method, Callback> methods) {
        Callback first = methods.values().iterator().next();
        return install(first, methods.keySet().toString(), () -> {
            Set<HookHandle> handles = new LinkedHashSet<>();
            try {
                methods.forEach((method, callback) -> {
                    if (!first.id.equals(callback.id)) throw new IllegalArgumentException("Mixed hook group");
                    handles.add(register(method, callback));
                });
                return handles;
            } catch (RuntimeException | Error failure) {
                for (HookHandle handle : handles) {
                    try { handle.unhook(); } catch (Throwable rollback) { failure.addSuppressed(rollback); }
                }
                throw failure;
            }
        });
    }
    public static Set<HookHandle> all(Class<?> type, String name, Callback callback) {
        return install(callback, type.getName() + "#" + name + "（全部重载）", () -> {
            Set<HookHandle> handles = new LinkedHashSet<>();
            try {
                Method[] methods = type.getDeclaredMethods();
                Arrays.sort(methods, java.util.Comparator.comparing(Method::toString));
                for (Method method : methods) if (method.getName().equals(name)) handles.add(register(method, callback));
                if (handles.isEmpty()) throw new IllegalStateException("No host method found");
                return handles;
            } catch (RuntimeException | Error failure) {
                for (HookHandle handle : handles) {
                    try { handle.unhook(); } catch (Throwable rollbackFailure) { failure.addSuppressed(rollbackFailure); }
                }
                throw failure;
            }
        });
    }
    private static HookHandle register(Executable executable, Callback callback) {
        XposedInterface api = framework;
        if (api == null) throw new IllegalStateException("Module has not been loaded");
        HookStatus.Target point = HookStatus.target(callback.id, executable.toString());
        point.alternative = callback.alternativeEntry();
        HookHandle handle = api.hook(executable).setId(callback.id)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> callback.intercept(chain, point));
        HookStatus.registered(point, () -> {
            // API 102 exposes metadata, not isActive(). Matching it does not prove ART dispatch.
            Executable resolved = executable instanceof Method method
                    ? executable.getDeclaringClass().getDeclaredMethod(method.getName(), method.getParameterTypes())
                    : executable.getDeclaringClass().getDeclaredConstructor(executable.getParameterTypes());
            if (!executable.equals(resolved) || !executable.equals(handle.getExecutable())
                    || !callback.id.equals(handle.getId())) throw new IllegalStateException("Hook target mismatch");
        });
        return handle;
    }
    private static Callback callback(Object[] parameters) {
        if (parameters.length == 0 || !(parameters[parameters.length - 1] instanceof Callback callback))
            throw new IllegalArgumentException("Missing hook callback");
        return callback;
    }
    private static Class<?>[] types(Object[] parameters) {
        Class<?>[] result = new Class<?>[parameters.length - 1];
        for (int i = 0; i < result.length; i++) {
            if (!(parameters[i] instanceof Class<?> type)) throw new IllegalArgumentException("Expected explicit parameter class");
            result[i] = type;
        }
        return result;
    }
    public static void error(Throwable failure) { Invocation invocation = current.get(); if (invocation != null) invocation.error(failure); }
    private static String signature(String type, String method, Object[] parameters) {
        StringBuilder result = new StringBuilder(type).append('#').append(method).append('(');
        for (int i = 0; i < parameters.length - 1; i++) {
            if (i > 0) result.append(", ");
            result.append(parameters[i] instanceof Class<?> c ? c.getTypeName() : parameters[i]);
        }
        return result.append(')').toString();
    }
}
