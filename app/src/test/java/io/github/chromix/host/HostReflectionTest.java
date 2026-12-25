package io.github.chromix.host;

import org.junit.Test;
import static org.junit.Assert.*;

public final class HostReflectionTest {
    interface DefaultValue { default String fallback() { return "default"; } }
    static class Parent { private int hidden = 7; private String parentOnly() { return "parent"; } }
    static class Host extends Parent implements DefaultValue {
        int calls;
        final RuntimeException failure = new IllegalStateException("host failure");
        private String select(Object value) { return "object"; }
        private String select(CharSequence value) { return "text"; }
        private String number(int value) { return "int:" + value; }
        private String number(long value) { return "long:" + value; }
        private String ambiguous(String value) { return "string"; }
        private String ambiguous(Integer value) { return "integer"; }
        private void fail() { calls++; throw failure; }
        private static String global() { return "static"; }
    }
    static class Constructed {
        final String kind;
        private Constructed(String value) { kind = "string"; }
        private Constructed(Integer value) { kind = "integer"; }
    }
    static class EqualOwner {
        @Override public boolean equals(Object other) { return other instanceof EqualOwner; }
        @Override public int hashCode() { return 1; }
    }
    @Test public void cachesExactMembersWithoutMixingAccessOrParameterTypes() throws Exception {
        Class<?>[] args = {Object.class};
        var first = HostReflection.declaredMethod(Host.class, "select", args);
        args[0] = CharSequence.class;
        assertSame(first, HostReflection.declaredMethod(Host.class, "select", Object.class));
        assertNotEquals(first, HostReflection.declaredMethod(Host.class, "select", args));
        assertThrows(NoSuchMethodException.class, () -> HostReflection.publicMethod(Host.class, "select", Object.class));
        assertThrows(NoSuchMethodException.class, () -> HostReflection.declaredMethod(Host.class, "parentOnly"));
        assertEquals(Parent.class, HostReflection.findMethodExact(Host.class, "parentOnly").getDeclaringClass());
        var privateConstructor = HostReflection.constructor(Constructed.class, false, Integer.class);
        assertSame(privateConstructor, HostReflection.constructor(Constructed.class, false, Integer.class));
        assertThrows(NoSuchMethodException.class, () -> HostReflection.constructor(Constructed.class, true, Integer.class));
        assertEquals(2, HostReflection.declaredMethods(Host.class, "select").size());
    }

    @Test public void resolvesInheritedMembersDefaultMethodsAndReferenceOverloads() {
        Host host = new Host();
        assertEquals("text", HostReflection.callMethod(host, "select", "value"));
        assertEquals("text", HostReflection.callMethod(host, "select", (Object) null));
        assertEquals("parent", HostReflection.callMethod(host, "parentOnly"));
        assertEquals("default", HostReflection.callMethod(host, "fallback"));
        assertEquals(7, HostReflection.getIntField(host, "hidden"));
        HostReflection.setObjectField(host, "hidden", 9);
        assertEquals(9, HostReflection.getIntField(host, "hidden"));
        assertEquals("static", HostReflection.callStaticMethod(Host.class, "global"));
    }
    @Test public void acceptsBoxingAndWideningButNeverNarrowsArguments() {
        Host host = new Host();
        assertEquals("int:3", HostReflection.callMethod(host, "number", 3));
        assertEquals("long:3", HostReflection.callMethod(host, "number", 3L));
        assertEquals("int:65", HostReflection.callMethod(host, "number", 'A'));
        assertThrows(HostReflection.Failure.class, () -> HostReflection.callMethod(host, "number", 3.5));
    }
    @Test public void ambiguousNullFailsUntilConstructorSignatureIsExplicit() {
        assertThrows(HostReflection.Failure.class, () -> HostReflection.callMethod(new Host(), "ambiguous", (Object) null));
        assertThrows(HostReflection.Failure.class, () -> HostReflection.newInstance(Constructed.class, (Object) null));
        Constructed value = (Constructed) HostReflection.newInstance(Constructed.class, new Class<?>[]{String.class}, (Object) null);
        assertEquals("string", value.kind);
    }
    @Test public void hostExceptionIsPreservedAndInvocationIsNotRetried() {
        Host host = new Host();
        HostReflection.Failure failure = assertThrows(HostReflection.Failure.class,
                () -> HostReflection.callMethod(host, "fail"));
        assertSame(host.failure, failure.getCause()); assertEquals(1, host.calls);
    }
    @Test public void additionalFieldsUseObjectIdentityAndCanBeRemoved() {
        Object first = new EqualOwner(), second = new EqualOwner();
        HostReflection.setAdditionalInstanceField(first, "state", "first");
        HostReflection.setAdditionalInstanceField(second, "state", "second");
        assertEquals("first", HostReflection.removeAdditionalInstanceField(first, "state"));
        assertNull(HostReflection.getAdditionalInstanceField(first, "state"));
        assertEquals("second", HostReflection.getAdditionalInstanceField(second, "state"));
        HostReflection.removeAdditionalInstanceField(second, "state");
    }
}
