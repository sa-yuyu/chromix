package io.github.chromix.host;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Host reflection only: no dependency on either Xposed API generation. */
public final class HostReflection {
    private HostReflection() { }
    private record Key(String name, List<Class<?>> types, boolean staticCall) { }
    private record Exact(String name, List<Class<?>> parameters, boolean publicOnly) { }
    static final class Members {
        final Map<Exact, Method> exact = new ConcurrentHashMap<>();
        final Map<Exact, Constructor<?>> exactConstructors = new ConcurrentHashMap<>();
        final Map<String, Field> declaredFields = new ConcurrentHashMap<>();
        final Map<String, List<Method>> groups = new ConcurrentHashMap<>();
        volatile List<Field> stringFields;
        final Map<Key, Method> methods = new ConcurrentHashMap<>();
        final Map<Key, Constructor<?>> constructors = new ConcurrentHashMap<>();
        final Map<String, Field> fields = new ConcurrentHashMap<>();
    }
    private static Members members(Class<?> type) { return HookCache.members(type); }

    public static Method declaredMethod(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException {
        return exactMethod(type, name, false, params);
    }

    public static Method publicMethod(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException {
        return exactMethod(type, name, true, params);
    }

    private static Method exactMethod(Class<?> type, String name, boolean publicOnly, Class<?>[] params)
            throws NoSuchMethodException {
        var methods = members(type).exact;
        var key = new Exact(name, List.of(params), publicOnly);
        Method found = methods.get(key);
        if (found != null) return found;
        found = publicOnly ? type.getMethod(name, params) : type.getDeclaredMethod(name, params);
        Method previous = methods.putIfAbsent(key, found);
        return previous == null ? found : previous;
    }

    public static Constructor<?> constructor(Class<?> type, boolean publicOnly, Class<?>... params)
            throws NoSuchMethodException {
        var constructors = members(type).exactConstructors;
        var key = new Exact("<init>", List.of(params), publicOnly);
        Constructor<?> found = constructors.get(key);
        if (found != null) return found;
        found = publicOnly ? type.getConstructor(params) : type.getDeclaredConstructor(params);
        Constructor<?> previous = constructors.putIfAbsent(key, found);
        return previous == null ? found : previous;
    }

    static Field declaredField(Class<?> type, String name) throws NoSuchFieldException {
        var fields = members(type).declaredFields;
        Field found = fields.get(name);
        if (found != null) return found;
        found = type.getDeclaredField(name);
        Field previous = fields.putIfAbsent(name, found);
        return previous == null ? found : previous;
    }

    static List<Method> declaredMethods(Class<?> type, String name) {
        return members(type).groups.computeIfAbsent(name, ignored -> {
            List<Method> found = new ArrayList<>();
            for (Method method : type.getDeclaredMethods()) {
                if (name.isEmpty() || method.getName().equals(name)) found.add(method);
            }
            if (!name.isEmpty()) found.sort(java.util.Comparator.comparing(Method::toString));
            return List.copyOf(found);
        });
    }

    static List<Field> stringFields(Class<?> type) {
        Members cache = members(type);
        List<Field> fields = cache.stringFields;
        if (fields != null) return fields;
        List<Field> found = new ArrayList<>();
        for (Field field : type.getDeclaredFields()) {
            if (field.getType() != String.class || Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            found.add(field);
        }
        return cache.stringFields = List.copyOf(found);
    }

    public static Class<?> findClass(String name, ClassLoader loader) {
        try { return Class.forName(name, false, loader); }
        catch (ClassNotFoundException failure) { throw new Failure(failure); }
    }
    public static Class<?> findClassIfExists(String name, ClassLoader loader) {
        try { return Class.forName(name, false, loader); }
        catch (ClassNotFoundException missing) { return null; }
    }
    public static Method findMethodExact(Class<?> type, String name, Class<?>... parameters) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try { Method method = declaredMethod(current, name, parameters); method.setAccessible(true); return method; }
            catch (NoSuchMethodException ignored) { }
        }
        throw new Failure(new NoSuchMethodException(type.getName() + "#" + name));
    }
    public static Object callMethod(Object owner, String name, Object... args) {
        Objects.requireNonNull(owner);
        return invoke(resolve(owner.getClass(), name, false, args), owner, args);
    }
    public static Object callStaticMethod(Class<?> type, String name, Object... args) {
        return invoke(resolve(type, name, true, args), null, args);
    }
    private static Object invoke(Method method, Object owner, Object[] args) {
        try { return method.invoke(owner, args); }
        catch (InvocationTargetException failure) { throw new Failure(failure.getCause()); }
        catch (ReflectiveOperationException failure) { throw new Failure(failure); }
    }
    public static Object newInstance(Class<?> type, Object... args) {
        Key key = key("<init>", false, args);
        Constructor<?> constructor = members(type).constructors.computeIfAbsent(key, ignored -> {
            Constructor<?> found = choose(Arrays.asList(type.getDeclaredConstructors()), args);
            found.setAccessible(true); return found;
        });
        return construct(constructor, args);
    }
    public static Object newInstance(Class<?> type, Class<?>[] parameters, Object... args) {
        try {
            Constructor<?> constructor = constructor(type, false, parameters);
            constructor.setAccessible(true); return construct(constructor, args);
        } catch (NoSuchMethodException failure) { throw new Failure(failure); }
    }
    private static Object construct(Constructor<?> constructor, Object[] args) {
        try { return constructor.newInstance(args); }
        catch (InvocationTargetException failure) { throw new Failure(failure.getCause()); }
        catch (ReflectiveOperationException failure) { throw new Failure(failure); }
    }
    private static Key key(String name, boolean staticCall, Object[] args) {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) types[i] = args[i] == null ? null : args[i].getClass();
        return new Key(name, Arrays.asList(types), staticCall);
    }
    private static Method resolve(Class<?> type, String name, boolean staticCall, Object[] args) {
        Key key = key(name, staticCall, args);
        return members(type).methods.computeIfAbsent(key, ignored -> {
            // Chrome can declare unrelated methods using framework types missing on this device.
            // Resolve exact signatures (including no-arg calls) without enumerating those methods.
            if (!key.types().contains(null)) {
                Class<?>[] parameters = key.types().toArray(new Class<?>[0]);
                for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                    try {
                        Method method = declaredMethod(current, name, parameters);
                        if (Modifier.isStatic(method.getModifiers()) == staticCall) {
                            method.setAccessible(true); return method;
                        }
                    } catch (NoSuchMethodException missing) { }
                }
            }
            Map<List<Class<?>>, Method> candidates = new LinkedHashMap<>();
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                for (Method method : current.getDeclaredMethods()) add(candidates, method, name, staticCall);
            }
            // Also include inherited interface default methods.
            for (Method method : type.getMethods()) add(candidates, method, name, staticCall);
            Method found = choose(new ArrayList<>(candidates.values()), args);
            found.setAccessible(true); return found;
        });
    }
    private static void add(Map<List<Class<?>>, Method> candidates, Method method, String name, boolean staticCall) {
        if (!method.getName().equals(name) || Modifier.isStatic(method.getModifiers()) != staticCall) return;
        List<Class<?>> signature = Arrays.asList(method.getParameterTypes());
        Method previous = candidates.get(signature);
        if (previous == null || previous.getDeclaringClass() == method.getDeclaringClass()
                && previous.isBridge() && !method.isBridge()) candidates.put(signature, method);
    }
    private static <T extends Executable> T choose(List<T> candidates, Object[] args) {
        List<T> matches = new ArrayList<>();
        for (T candidate : candidates) {
            Class<?>[] parameters = candidate.getParameterTypes();
            if (parameters.length != args.length) continue;
            boolean matchesAll = true;
            for (int i = 0; i < args.length; i++) if (cost(parameters[i], args[i]) < 0) { matchesAll = false; break; }
            if (matchesAll) matches.add(candidate);
        }
        List<T> best = new ArrayList<>();
        for (T candidate : matches) {
            boolean dominated = false;
            for (T other : matches) if (other != candidate && better(other, candidate, args)) { dominated = true; break; }
            if (!dominated) best.add(candidate);
        }
        if (best.size() != 1) throw new Failure(new NoSuchMethodException(
                best.isEmpty() ? "No compatible host member" : "Ambiguous host member; use explicit parameter types"));
        return best.get(0);
    }
    private static boolean better(Executable a, Executable b, Object[] args) {
        Class<?>[] left = a.getParameterTypes(), right = b.getParameterTypes();
        boolean strict = false;
        for (int i = 0; i < args.length; i++) {
            if (left[i] == right[i]) continue;
            int lc = cost(left[i], args[i]), rc = cost(right[i], args[i]);
            if (lc < rc) { strict = true; continue; }
            if (lc > rc || !right[i].isAssignableFrom(left[i])) return false;
            strict = true;
        }
        return strict;
    }
    private static int cost(Class<?> parameter, Object value) {
        if (value == null) return parameter.isPrimitive() ? -1 : 3;
        Class<?> actual = value.getClass();
        if (parameter == actual) return 0;
        if (!parameter.isPrimitive()) return parameter.isAssignableFrom(actual) ? 3 : -1;
        if (parameter == boolean.class) return actual == Boolean.class ? 1 : -1;
        String path = actual == Byte.class ? "BSIJFD" : actual == Short.class ? "SIJFD"
                : actual == Character.class ? "CIJFD" : actual == Integer.class ? "IJFD"
                : actual == Long.class ? "JFD" : actual == Float.class ? "FD" : actual == Double.class ? "D" : "";
        char target = parameter == byte.class ? 'B' : parameter == short.class ? 'S'
                : parameter == char.class ? 'C' : parameter == int.class ? 'I' : parameter == long.class ? 'J'
                : parameter == float.class ? 'F' : parameter == double.class ? 'D' : '?';
        int distance = path.indexOf(target);
        return distance < 0 ? -1 : distance + 1;
    }
    private static Field field(Class<?> type, String name) {
        return members(type).fields.computeIfAbsent(name, ignored -> {
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                try { Field field = declaredField(current, name); field.setAccessible(true); return field; }
                catch (NoSuchFieldException missing) { }
            }
            throw new Failure(new NoSuchFieldException(type.getName() + "#" + name));
        });
    }
    public static Object getObjectField(Object owner, String name) {
        try { return field(owner.getClass(), name).get(owner); }
        catch (IllegalAccessException failure) { throw new Failure(failure); }
    }
    public static void setObjectField(Object owner, String name, Object value) {
        try { field(owner.getClass(), name).set(owner, value); }
        catch (IllegalAccessException failure) { throw new Failure(failure); }
    }
    public static int getIntField(Object owner, String name) { return (Integer) getObjectField(owner, name); }

    private static final ReferenceQueue<Object> collected = new ReferenceQueue<>();
    private static final Map<IdentityReference, Map<String, Object>> extras = new HashMap<>();
    private static final class IdentityReference extends WeakReference<Object> {
        private final int hash;
        IdentityReference(Object owner, boolean track) {
            super(Objects.requireNonNull(owner), track ? collected : null); hash = System.identityHashCode(owner);
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return this == other || other instanceof IdentityReference reference && get() != null && get() == reference.get();
        }
    }
    private static void reap() { Object reference; while ((reference = collected.poll()) != null) extras.remove(reference); }
    public static synchronized Object getAdditionalInstanceField(Object owner, String key) {
        reap(); Map<String, Object> values = extras.get(new IdentityReference(owner, false));
        return values == null ? null : values.get(key);
    }
    public static synchronized void setAdditionalInstanceField(Object owner, String key, Object value) {
        reap(); extras.computeIfAbsent(new IdentityReference(owner, true), ignored -> new HashMap<>()).put(key, value);
    }
    public static synchronized Object removeAdditionalInstanceField(Object owner, String key) {
        reap(); IdentityReference reference = new IdentityReference(owner, false);
        Map<String, Object> values = extras.get(reference);
        if (values == null) return null;
        Object value = values.remove(key); if (values.isEmpty()) extras.remove(reference); return value;
    }
    public static final class Failure extends RuntimeException {
        public Failure(Throwable cause) { super("Host reflection failed", cause); }
    }
}
